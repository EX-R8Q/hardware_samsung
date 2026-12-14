/*
 * SPDX-FileCopyrightText: The LineageOS Project
 * SPDX-License-Identifier: Apache-2.0
 */

#define LOG_TAG "EffectProxySec"

#include <errno.h>
#include <stdlib.h>
#include <string.h>

#include <atomic>
#include <new>

#include <hardware/audio.h>
#include <hardware/audio_effect.h>
#include <log/log.h>
#include <media/EffectsFactoryApi.h>

#include "EffectsFactory.h"

namespace android {

namespace {

enum {
    SUB_FX_HOST = 0,
    SUB_FX_OFFLOAD = 1,
    SUB_FX_COUNT = 2,
};

constexpr uint32_t kProxyReplySizeMax = 64 * 1024;  // must be power of two
constexpr uint32_t kProxyReplySizeDefault = 32;     // must be power of two

// Adapt Sound (MySound / dha) proxy UUID from audio_effects.xml:
// 37155c20-50bb-11e3-9fac-0002a5d5c51b
constexpr effect_uuid_t kMySoundProxyUuid = {
        0x37155c20, 0x50bb, 0x11e3, 0x9fac, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b},
};
constexpr uint32_t kMySoundGainBytes = 12;

bool IsSameUuid(const effect_uuid_t& a, const effect_uuid_t& b) {
    return memcmp(&a, &b, sizeof(effect_uuid_t)) == 0;
}

struct EffectContext {
    const struct effect_interface_s* common_itfe;
    sub_effect_entry_t** sube;
    effect_descriptor_t* desc;
    audio_effect_library_t** aeli;
    effect_handle_t eHandle[SUB_FX_COUNT];
    int index;
    int32_t sessionId;
    int32_t ioId;
    effect_uuid_t uuid;
    char* replyData;
    uint32_t replySize;
    std::atomic<bool> enabled;
    size_t frameSizeBytes;
};

// Stub descriptor returned during initial factory load; replaced by the SW
// sub-effect descriptor (with the proxy UUID) in EffectsXmlConfigLoader.
const effect_descriptor_t gProxyDescriptor = {
        EFFECT_UUID_INITIALIZER,
        {0xaf8da7e0, 0x2ca1, 0x11e3, 0xb71d, {0x00, 0x02, 0xa5, 0xd5, 0xc5, 0x1b}},
        EFFECT_CONTROL_API_VERSION,
        (EFFECT_FLAG_TYPE_INSERT | EFFECT_FLAG_INSERT_LAST | EFFECT_FLAG_VOLUME_CTRL),
        0,
        1,
        "Samsung Effect Proxy",
        "LineageOS",
};

int Effect_process(effect_handle_t self, audio_buffer_t* inBuffer, audio_buffer_t* outBuffer) {
    auto* pContext = reinterpret_cast<EffectContext*>(self);
    if (pContext == nullptr) {
        return 0;
    }

    if (pContext->index == SUB_FX_HOST && pContext->eHandle[SUB_FX_HOST] != nullptr) {
        // Samsung's SW effects (e.g. libaudiosaplus_sec.so) keep returning 0
        // after EFFECT_CMD_DISABLE, causing AudioFlinger to keep calling
        // process() until MAX_DISABLE_TIME_MS expires (~5-10s). Return -ENODATA
        // immediately once disabled so AudioFlinger transitions to IDLE on the
        // very next buffer.
        if (!pContext->enabled.load(std::memory_order_acquire)) {
            if (inBuffer != nullptr && outBuffer != nullptr && inBuffer->raw != nullptr &&
                outBuffer->raw != nullptr && inBuffer->raw != outBuffer->raw &&
                pContext->frameSizeBytes > 0) {
                memcpy(outBuffer->raw, inBuffer->raw,
                       inBuffer->frameCount * pContext->frameSizeBytes);
            }
            return -ENODATA;
        }
        return (*pContext->eHandle[SUB_FX_HOST])
                ->process(pContext->eHandle[SUB_FX_HOST], inBuffer, outBuffer);
    }

    return 0;
}

int Effect_command(effect_handle_t self, uint32_t cmdCode, uint32_t cmdSize, void* pCmdData,
                   uint32_t* replySize, void* pReplyData) {
    auto* pContext = reinterpret_cast<EffectContext*>(self);
    if (pContext == nullptr) {
        return -EINVAL;
    }

    int status = 0;

    if (pContext->eHandle[SUB_FX_HOST] == nullptr) {
        status = pContext->aeli[SUB_FX_HOST]->create_effect(
                &pContext->desc[SUB_FX_HOST].uuid, pContext->sessionId, pContext->ioId,
                &pContext->eHandle[SUB_FX_HOST]);
        if (status != 0 || pContext->eHandle[SUB_FX_HOST] == nullptr) {
            return status != 0 ? status : -EINVAL;
        }
    }

    if (pContext->eHandle[SUB_FX_OFFLOAD] == nullptr) {
        status = pContext->aeli[SUB_FX_OFFLOAD]->create_effect(
                &pContext->desc[SUB_FX_OFFLOAD].uuid, pContext->sessionId, pContext->ioId,
                &pContext->eHandle[SUB_FX_OFFLOAD]);
        if (status != 0 || pContext->eHandle[SUB_FX_OFFLOAD] == nullptr) {
            pContext->eHandle[SUB_FX_OFFLOAD] = nullptr;
        }
        pContext->index = SUB_FX_HOST;
    }

    if (cmdCode == EFFECT_CMD_OFFLOAD) {
        if (replySize == nullptr || pReplyData == nullptr || *replySize < sizeof(int)) {
            return -EINVAL;
        }
        if (cmdSize < sizeof(effect_offload_param_t) || pCmdData == nullptr) {
            *reinterpret_cast<int*>(pReplyData) = -EINVAL;
            return -EINVAL;
        }

        const auto* offloadParam = reinterpret_cast<const effect_offload_param_t*>(pCmdData);
        pContext->index = offloadParam->isOffload ? SUB_FX_OFFLOAD : SUB_FX_HOST;
        if (pContext->eHandle[pContext->index] == nullptr) {
            *reinterpret_cast<int*>(pReplyData) = -EINVAL;
            return -EINVAL;
        }
        pContext->ioId = offloadParam->ioHandle;

        // Forward EFFECT_CMD_OFFLOAD to the SW host effect as well.
        // Samsung's SW SoundAlive (libaudiosaplus_sec.so) tracks mIsOffload so
        // EFFECT_CMD_SET_VOLUME passes the volume through to the offload HAL
        // when offloaded instead of applying SW volume and returning unity.
        if (pContext->eHandle[SUB_FX_HOST] != nullptr) {
            int hostReply = 0;
            uint32_t hostReplySize = sizeof(hostReply);
            (*pContext->eHandle[SUB_FX_HOST])
                    ->command(pContext->eHandle[SUB_FX_HOST], cmdCode, cmdSize, pCmdData,
                              &hostReplySize, &hostReply);
        }

        if (pContext->eHandle[SUB_FX_OFFLOAD] != nullptr) {
            return (*pContext->eHandle[SUB_FX_OFFLOAD])
                    ->command(pContext->eHandle[SUB_FX_OFFLOAD], cmdCode, cmdSize, pCmdData,
                              replySize, pReplyData);
        }

        *reinterpret_cast<int*>(pReplyData) = 0;
        return 0;
    }

    if (pContext->index != SUB_FX_HOST && pContext->index != SUB_FX_OFFLOAD) {
        return -EINVAL;
    }

    uint32_t tmpSize = 0;
    if (replySize != nullptr) {
        tmpSize = pContext->replySize;
        while (tmpSize < *replySize && tmpSize < kProxyReplySizeMax) {
            tmpSize *= 2;
        }
        if (tmpSize > pContext->replySize) {
            char* newBuf = static_cast<char*>(realloc(pContext->replyData, tmpSize));
            if (newBuf == nullptr) {
                return -ENOMEM;
            }
            pContext->replyData = newBuf;
            pContext->replySize = tmpSize;
        }
        if (tmpSize > *replySize) {
            tmpSize = *replySize;
        }
    }

    // Adapt Sound (MySound / dha) expects 12 gain bytes in param->data with
    // psize == 12 and vsize == 0 (libmysound.so checks psize == 12 while
    // Offload_MySound in libaudioeffectoffload.so checks psize + vsize == 12).
    // Android's Java AudioEffect JNI rejects vsize == 0, so apps pass a dummy
    // value byte; strip it here before forwarding to both sub-effects.
    uint8_t mySoundNormalized[sizeof(effect_param_t) + kMySoundGainBytes];
    if (cmdCode == EFFECT_CMD_SET_PARAM && pCmdData != nullptr &&
        cmdSize >= sizeof(effect_param_t) + kMySoundGainBytes &&
        IsSameUuid(pContext->uuid, kMySoundProxyUuid)) {
        const auto* orig = reinterpret_cast<const effect_param_t*>(pCmdData);
        if (orig->psize == kMySoundGainBytes && orig->vsize > 0) {
            auto* norm = reinterpret_cast<effect_param_t*>(mySoundNormalized);
            norm->status = orig->status;
            norm->psize = kMySoundGainBytes;
            norm->vsize = 0;
            memcpy(norm->data, orig->data, kMySoundGainBytes);
            pCmdData = mySoundNormalized;
            cmdSize = sizeof(mySoundNormalized);
        }
    }

    // Samsung's libaudioeffectoffload.so is write-only (it sends ALSA mixer
    // controls to the ADSP and does not populate EFFECT_CMD_SET_VOLUME or
    // EFFECT_CMD_GET_PARAM replies). Always route the caller's reply buffer to
    // SUB_FX_HOST (matching stock Samsung libeffectproxy.so) while keeping
    // SUB_FX_OFFLOAD in sync using the scratch reply buffer.
    if (pContext->eHandle[SUB_FX_HOST] != nullptr) {
        status = (*pContext->eHandle[SUB_FX_HOST])
                         ->command(pContext->eHandle[SUB_FX_HOST], cmdCode, cmdSize, pCmdData,
                                   replySize, pReplyData);
    }

    if (pContext->eHandle[SUB_FX_OFFLOAD] != nullptr) {
        uint32_t offloadReplySize = tmpSize;
        (*pContext->eHandle[SUB_FX_OFFLOAD])
                ->command(pContext->eHandle[SUB_FX_OFFLOAD], cmdCode, cmdSize, pCmdData,
                          replySize == nullptr ? nullptr : &offloadReplySize,
                          pReplyData == nullptr ? nullptr : pContext->replyData);
    }

    if (status == 0) {
        if (cmdCode == EFFECT_CMD_ENABLE) {
            pContext->enabled.store(true, std::memory_order_release);
        } else if (cmdCode == EFFECT_CMD_DISABLE) {
            pContext->enabled.store(false, std::memory_order_release);
        } else if (cmdCode == EFFECT_CMD_SET_CONFIG && pCmdData != nullptr &&
                   cmdSize >= sizeof(effect_config_t)) {
            const auto* cfg = reinterpret_cast<const effect_config_t*>(pCmdData);
            const uint32_t ch = audio_channel_count_from_out_mask(cfg->outputCfg.channels);
            const size_t bps =
                    audio_bytes_per_sample(static_cast<audio_format_t>(cfg->outputCfg.format));
            pContext->frameSizeBytes = ch * bps;
        }
    }

    return status;
}

int Effect_getDescriptor(effect_handle_t self, effect_descriptor_t* pDescriptor) {
    auto* pContext = reinterpret_cast<EffectContext*>(self);
    if (pContext == nullptr || pDescriptor == nullptr || pContext->desc == nullptr) {
        return -EINVAL;
    }

    *pDescriptor = pContext->desc[SUB_FX_HOST];
    pDescriptor->uuid = pContext->uuid;
    if (pContext->eHandle[SUB_FX_OFFLOAD] != nullptr) {
        pDescriptor->flags |= EFFECT_FLAG_OFFLOAD_SUPPORTED;
    } else {
        pDescriptor->flags &= ~EFFECT_FLAG_OFFLOAD_SUPPORTED;
    }
    return 0;
}

const struct effect_interface_s gEffectInterface = {
        Effect_process,
        Effect_command,
        Effect_getDescriptor,
        nullptr,
};

int EffectProxyCreate(const effect_uuid_t* uuid, int32_t sessionId, int32_t ioId,
                      effect_handle_t* pHandle) {
    if (pHandle == nullptr || uuid == nullptr) {
        ALOGE("EffectProxyCreate() called with NULL pointer");
        return -EINVAL;
    }

    auto* pContext = new EffectContext();
    pContext->sessionId = sessionId;
    pContext->ioId = ioId;
    pContext->uuid = *uuid;
    pContext->common_itfe = &gEffectInterface;
    pContext->index = SUB_FX_HOST;
    pContext->enabled.store(false, std::memory_order_relaxed);
    pContext->frameSizeBytes = 0;
    pContext->eHandle[SUB_FX_HOST] = nullptr;
    pContext->eHandle[SUB_FX_OFFLOAD] = nullptr;

    auto* desc = new effect_descriptor_t[SUB_FX_COUNT];
    auto* aeli = new audio_effect_library_t*[SUB_FX_COUNT];
    auto* sube = new sub_effect_entry_t*[SUB_FX_COUNT];
    pContext->sube = new sub_effect_entry_t*[SUB_FX_COUNT];
    pContext->desc = new effect_descriptor_t[SUB_FX_COUNT];
    pContext->aeli = new audio_effect_library_t*[SUB_FX_COUNT];

    const int retValue = EffectGetSubEffects(uuid, sube, SUB_FX_COUNT);
    if (retValue != SUB_FX_COUNT) {
        ALOGE("EffectProxyCreate() could not get sub effects");
        delete[] sube;
        delete[] desc;
        delete[] aeli;
        delete[] pContext->sube;
        delete[] pContext->desc;
        delete[] pContext->aeli;
        delete pContext;
        return -EINVAL;
    }

    desc[0] = *static_cast<effect_descriptor_t*>(sube[0]->object);
    desc[1] = *static_cast<effect_descriptor_t*>(sube[1]->object);
    aeli[0] = sube[0]->lib->desc;
    aeli[1] = sube[1]->lib->desc;

    if ((desc[0].flags & EFFECT_FLAG_HW_ACC_TUNNEL) &&
        !(desc[1].flags & EFFECT_FLAG_HW_ACC_TUNNEL)) {
        pContext->sube[SUB_FX_OFFLOAD] = sube[0];
        pContext->desc[SUB_FX_OFFLOAD] = desc[0];
        pContext->aeli[SUB_FX_OFFLOAD] = aeli[0];
        pContext->sube[SUB_FX_HOST] = sube[1];
        pContext->desc[SUB_FX_HOST] = desc[1];
        pContext->aeli[SUB_FX_HOST] = aeli[1];
    } else if ((desc[1].flags & EFFECT_FLAG_HW_ACC_TUNNEL) &&
               !(desc[0].flags & EFFECT_FLAG_HW_ACC_TUNNEL)) {
        pContext->sube[SUB_FX_HOST] = sube[0];
        pContext->desc[SUB_FX_HOST] = desc[0];
        pContext->aeli[SUB_FX_HOST] = aeli[0];
        pContext->sube[SUB_FX_OFFLOAD] = sube[1];
        pContext->desc[SUB_FX_OFFLOAD] = desc[1];
        pContext->aeli[SUB_FX_OFFLOAD] = aeli[1];
    } else {
        ALOGE("Both sub-effects have (or lack) EFFECT_FLAG_HW_ACC_TUNNEL");
        delete[] sube;
        delete[] desc;
        delete[] aeli;
        delete[] pContext->sube;
        delete[] pContext->desc;
        delete[] pContext->aeli;
        delete pContext;
        return -EINVAL;
    }

    delete[] desc;
    delete[] aeli;
    delete[] sube;

    pContext->replySize = kProxyReplySizeDefault;
    pContext->replyData = static_cast<char*>(malloc(kProxyReplySizeDefault));
    if (pContext->replyData == nullptr) {
        delete[] pContext->sube;
        delete[] pContext->desc;
        delete[] pContext->aeli;
        delete pContext;
        return -ENOMEM;
    }

    *pHandle = reinterpret_cast<effect_handle_t>(pContext);
    return 0;
}

int EffectProxyRelease(effect_handle_t handle) {
    auto* pContext = reinterpret_cast<EffectContext*>(handle);
    if (pContext == nullptr) {
        return -EINVAL;
    }

    delete[] pContext->desc;
    free(pContext->replyData);

    if (pContext->eHandle[SUB_FX_HOST] != nullptr) {
        pContext->aeli[SUB_FX_HOST]->release_effect(pContext->eHandle[SUB_FX_HOST]);
    }
    if (pContext->eHandle[SUB_FX_OFFLOAD] != nullptr) {
        pContext->aeli[SUB_FX_OFFLOAD]->release_effect(pContext->eHandle[SUB_FX_OFFLOAD]);
    }
    delete[] pContext->aeli;
    delete[] pContext->sube;
    delete pContext;
    return 0;
}

int EffectProxyGetDescriptor(const effect_uuid_t* uuid, effect_descriptor_t* pDescriptor) {
    if (pDescriptor == nullptr || uuid == nullptr) {
        return -EINVAL;
    }
    *pDescriptor = gProxyDescriptor;
    return 0;
}

}  // namespace

}  // namespace android

extern "C" {

__attribute__((visibility("default"))) audio_effect_library_t AUDIO_EFFECT_LIBRARY_INFO_SYM = {
        .tag = AUDIO_EFFECT_LIBRARY_TAG,
        .version = EFFECT_LIBRARY_API_VERSION,
        .name = "Samsung Effect Proxy",
        .implementor = "LineageOS",
        .create_effect = android::EffectProxyCreate,
        .release_effect = android::EffectProxyRelease,
        .get_descriptor = android::EffectProxyGetDescriptor,
        .create_effect_3_1 = nullptr,
};

}  // extern "C"
