// cc -Iapp/src/main/jni/moonlight-core/moonlight-common-c/src app/src/test/native/PcmPassthroughTest.c $(pkg-config --cflags --libs opus) -o /tmp/test-pcm
#include <assert.h>
#include <stdio.h>
#include <string.h>
#include <Limelight.h>
#include "../../main/jni/moonlight-core/pcm_passthrough.h"

static void checkFormat(OPUS_MULTISTREAM_CONFIGURATION config) {
    PcmPassthrough state = {0};
    opus_int16 raw[240 * 6];
    int bytes = config.channelCount * 240 * sizeof(opus_int16);
    for (int i = 0; i < 240 * config.channelCount; i++) raw[i] = (i % 32) * 300;
    unsigned char packet[2880];
    int error;
    OpusMSEncoder* encoder = opus_multistream_encoder_create(48000, config.channelCount,
        config.streams, config.coupledStreams, config.mapping, OPUS_APPLICATION_RESTRICTED_LOWDELAY, &error);
    assert(encoder);
    int len = opus_multistream_encode(encoder, raw, 240, packet, sizeof(packet));
    assert(len > 0 && len < bytes);
    assert(!pcmFrame(&state, &config, packet, len));
    assert(!pcmFrame(&state, &config, NULL, 0));
    assert(!pcmFrame(&state, &config, packet, len));
    assert(state.mode == PCM_PROBING && state.consecutiveOpus == 1);
    // A valid PCM frame after an isolated bad packet is still bit-exact.
    assert(pcmFrame(&state, &config, (unsigned char*)raw, bytes) == (unsigned char*)raw);
    for (int i = 0; i < 4; i++) assert(!pcmFrame(&state, &config, packet, len));
    assert(state.mode == PCM_RAW);
    assert(!pcmFrame(&state, &config, NULL, 0));
    resetPcmPassthrough(&state);

    OpusMSDecoder* reference = opus_multistream_decoder_create(48000, config.channelCount,
        config.streams, config.coupledStreams, config.mapping, &error);
    assert(reference);
    for (int i = 0; i < 8; i++) {
        opus_int16 expected[240 * 6];
        len = opus_multistream_encode(encoder, raw, 240, packet, sizeof(packet));
        assert(len > 0 && len < bytes);
        // Drop one packet after selection. Compare both PLC and subsequent frames.
        const unsigned char* input = i == 5 ? NULL : packet;
        if (!input) len = 0;
        assert(opus_multistream_decode(reference, input, len, expected, 240, 0) == 240);
        const unsigned char* output = pcmFrame(&state, &config, input, len);
        if (i < 2) assert(!output);
        else assert(output && !memcmp(output, expected, bytes));
    }
    assert(state.mode == PCM_DECODE_OPUS);
    memset(packet, 0xff, sizeof(packet));
    assert(!pcmFrame(&state, &config, packet, bytes));
    assert(state.mode == PCM_DECODE_OPUS);
    resetPcmPassthrough(&state);
    assert(!state.decoder && state.mode == PCM_PROBING);
    opus_multistream_decoder_destroy(reference);
    opus_multistream_encoder_destroy(encoder);
}

int main(void) {
    checkFormat((OPUS_MULTISTREAM_CONFIGURATION){48000, 2, 1, 1, 240, {0, 1}});
    checkFormat((OPUS_MULTISTREAM_CONFIGURATION){48000, 6, 4, 2, 240, {0, 4, 1, 5, 2, 3}});
    puts("PCM and Opus fallback tests passed");
}
