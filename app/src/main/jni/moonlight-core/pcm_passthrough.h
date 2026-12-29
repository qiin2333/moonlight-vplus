#pragma once

#include <stddef.h>
#include <Limelight.h>
#include <opus_multistream.h>

// Sunshine PCM is one 5 ms packet at 48 kHz, stereo or 5.1. Older hosts
// silently ignore x-ml-audio.codec and keep sending Opus instead.
typedef struct {
    enum { PCM_PROBING, PCM_RAW, PCM_DECODE_OPUS } mode;
    int consecutiveOpus;
    OpusMSDecoder* decoder;
    opus_int16 decoded[240 * 6];
} PcmPassthrough;

static void resetPcmPassthrough(PcmPassthrough* state) {
    if (state->decoder) opus_multistream_decoder_destroy(state->decoder);
    *state = (PcmPassthrough){0};
}

// Return only a complete S16 frame, or NULL to suppress unverified data.
// Once selected, never reinterpret a damaged packet as a change of format.
static const unsigned char* pcmFrame(PcmPassthrough* state,
                                    const OPUS_MULTISTREAM_CONFIGURATION* config,
                                    const unsigned char* packet, int length) {
    if (config->sampleRate != 48000 || config->samplesPerFrame != 240 ||
        (config->channelCount != 2 && config->channelCount != 6)) return NULL;

    const int frameBytes = config->channelCount * config->samplesPerFrame * sizeof(opus_int16);
    // AudioStream signals packet loss with (NULL, 0). Only a selected Opus
    // decoder can conceal the loss and advance its state by one frame.
    const bool concealLoss = state->mode == PCM_DECODE_OPUS && !packet && length == 0;
    if ((!packet || length <= 0) && !concealLoss) {
        state->consecutiveOpus = 0;
        return NULL;
    }
    if (state->mode != PCM_DECODE_OPUS && length == frameBytes) {
        state->mode = PCM_RAW;
        return packet;
    }
    if (state->mode == PCM_RAW) return NULL;

    if (state->mode == PCM_PROBING) {
        if (length > frameBytes ||
            opus_packet_get_nb_samples(packet, length, config->sampleRate) != config->samplesPerFrame) {
            state->consecutiveOpus = 0;
            return NULL;
        }
        if (!state->decoder) {
            int error;
            state->decoder = opus_multistream_decoder_create(config->sampleRate, config->channelCount,
                config->streams, config->coupledStreams, config->mapping, &error);
            if (!state->decoder) return NULL;
        }
    }

    int samples = opus_multistream_decode(state->decoder, packet, length,
                                         state->decoded, config->samplesPerFrame, 0);
    if (samples != config->samplesPerFrame) {
        state->consecutiveOpus = 0;
        return NULL;
    }
    // A single truncated PCM packet may accidentally parse as Opus.
    if (state->mode == PCM_PROBING) {
        if (++state->consecutiveOpus < 3) return NULL;
        state->mode = PCM_DECODE_OPUS;
    }
    return (const unsigned char*)state->decoded;
}
