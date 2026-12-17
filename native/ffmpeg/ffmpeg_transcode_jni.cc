/*
 * Aria's lossless-source transcoder. The application accepts FLAC and PCM WAV
 * only; metadata and artwork are applied by the Kotlin publication pipeline.
 * This file is compiled into libffmpegJNI.so alongside Media3's decoder JNI.
 *
 * Copyright (C) 2026 Aria contributors
 * SPDX-License-Identifier: GPL-3.0-or-later
 */
#include <jni.h>
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <string>

extern "C" {
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libavutil/audio_fifo.h>
#include <libavutil/channel_layout.h>
#include <libavutil/error.h>
#include <libavutil/mathematics.h>
#include <libavutil/mem.h>
#include <libavutil/samplefmt.h>
}

namespace {

void throwIOException(JNIEnv* env, const std::string& message) {
  jclass type = env->FindClass("java/io/IOException");
  if (type) env->ThrowNew(type, message.c_str());
}

std::string avMessage(int error) {
  char text[AV_ERROR_MAX_STRING_SIZE] = {};
  av_strerror(error, text, sizeof(text));
  return text;
}

bool cancelled(JNIEnv* env, jobject cancellation) {
  if (!cancellation) return false;
  jclass type = env->GetObjectClass(cancellation);
  if (!type) return true;
  jmethodID method = env->GetMethodID(type, "getAsBoolean", "()Z");
  if (!method) return true;
  const bool value = env->CallBooleanMethod(cancellation, method) == JNI_TRUE;
  return value || env->ExceptionCheck();
}

double readSample(const uint8_t* plane, int index, AVSampleFormat format) {
  switch (format) {
    case AV_SAMPLE_FMT_U8: return (static_cast<const uint8_t*>(static_cast<const void*>(plane))[index] - 128) / 128.0;
    case AV_SAMPLE_FMT_U8P: return (static_cast<const uint8_t*>(static_cast<const void*>(plane))[index] - 128) / 128.0;
    case AV_SAMPLE_FMT_S16: case AV_SAMPLE_FMT_S16P:
      return static_cast<const int16_t*>(static_cast<const void*>(plane))[index] / 32768.0;
    case AV_SAMPLE_FMT_S32: case AV_SAMPLE_FMT_S32P:
      return static_cast<const int32_t*>(static_cast<const void*>(plane))[index] / 2147483648.0;
    case AV_SAMPLE_FMT_S64: case AV_SAMPLE_FMT_S64P:
      return static_cast<double>(static_cast<const int64_t*>(static_cast<const void*>(plane))[index] / 9223372036854775808.0L);
    case AV_SAMPLE_FMT_FLT: case AV_SAMPLE_FMT_FLTP:
      return static_cast<const float*>(static_cast<const void*>(plane))[index];
    case AV_SAMPLE_FMT_DBL: case AV_SAMPLE_FMT_DBLP:
      return static_cast<const double*>(static_cast<const void*>(plane))[index];
    default: return std::nan("");
  }
}

void writeSample(uint8_t* plane, int index, AVSampleFormat format, double value) {
  value = std::max(-1.0, std::min(value, 1.0));
  switch (format) {
    case AV_SAMPLE_FMT_U8: case AV_SAMPLE_FMT_U8P:
      static_cast<uint8_t*>(static_cast<void*>(plane))[index] = static_cast<uint8_t>(std::lround(value * 127.0 + 128.0)); break;
    case AV_SAMPLE_FMT_S16: case AV_SAMPLE_FMT_S16P:
      static_cast<int16_t*>(static_cast<void*>(plane))[index] = static_cast<int16_t>(std::lround(value * 32767.0)); break;
    case AV_SAMPLE_FMT_S32: case AV_SAMPLE_FMT_S32P:
      static_cast<int32_t*>(static_cast<void*>(plane))[index] = static_cast<int32_t>(value * 2147483647.0); break;
    case AV_SAMPLE_FMT_S64: case AV_SAMPLE_FMT_S64P:
      static_cast<int64_t*>(static_cast<void*>(plane))[index] = static_cast<int64_t>(value * 9223372036854775807.0); break;
    case AV_SAMPLE_FMT_FLT: case AV_SAMPLE_FMT_FLTP:
      static_cast<float*>(static_cast<void*>(plane))[index] = static_cast<float>(value); break;
    case AV_SAMPLE_FMT_DBL: case AV_SAMPLE_FMT_DBLP:
      static_cast<double*>(static_cast<void*>(plane))[index] = value; break;
    default: break;
  }
}

bool supportedSampleFormat(AVSampleFormat format) {
  return format == AV_SAMPLE_FMT_U8 || format == AV_SAMPLE_FMT_U8P ||
      format == AV_SAMPLE_FMT_S16 || format == AV_SAMPLE_FMT_S16P ||
      format == AV_SAMPLE_FMT_S32 || format == AV_SAMPLE_FMT_S32P ||
      format == AV_SAMPLE_FMT_S64 || format == AV_SAMPLE_FMT_S64P ||
      format == AV_SAMPLE_FMT_FLT || format == AV_SAMPLE_FMT_FLTP ||
      format == AV_SAMPLE_FMT_DBL || format == AV_SAMPLE_FMT_DBLP;
}

AVSampleFormat chooseSampleFormat(const AVCodec* codec) {
  const AVSampleFormat preferred[] = {AV_SAMPLE_FMT_FLTP, AV_SAMPLE_FMT_S16P,
      AV_SAMPLE_FMT_FLT, AV_SAMPLE_FMT_S16, AV_SAMPLE_FMT_S32P,
      AV_SAMPLE_FMT_S32, AV_SAMPLE_FMT_DBLP, AV_SAMPLE_FMT_DBL};
  const void* configuration = nullptr;
  if (avcodec_get_supported_config(nullptr, codec, AV_CODEC_CONFIG_SAMPLE_FORMAT,
                                   0, &configuration, nullptr) < 0) {
    return AV_SAMPLE_FMT_NONE;
  }
  const auto* supported = static_cast<const AVSampleFormat*>(configuration);
  if (!supported) return AV_SAMPLE_FMT_FLTP;
  for (AVSampleFormat candidate : preferred) {
    for (const AVSampleFormat* current = supported;
         *current != AV_SAMPLE_FMT_NONE; ++current) {
      if (*current == candidate) return candidate;
    }
  }
  return AV_SAMPLE_FMT_NONE;
}

int encodePackets(AVCodecContext* encoder, AVFormatContext* output,
                  AVStream* stream, AVFrame* frame, const char** failedStage) {
  *failedStage = "send frame to encoder";
  int result = avcodec_send_frame(encoder, frame);
  if (result < 0) return result;
  AVPacket* packet = av_packet_alloc();
  if (!packet) return AVERROR(ENOMEM);
  *failedStage = "receive encoded packet";
  while ((result = avcodec_receive_packet(encoder, packet)) >= 0) {
    av_packet_rescale_ts(packet, encoder->time_base, stream->time_base);
    packet->stream_index = stream->index;
    *failedStage = "mux/write encoded packet";
    result = av_interleaved_write_frame(output, packet);
    av_packet_unref(packet);
    if (result < 0) break;
  }
  if (result == AVERROR(EAGAIN) || result == AVERROR_EOF) result = 0;
  av_packet_free(&packet);
  return result;
}

int transcode(JNIEnv* env, const char* inputPath, const char* outputPath,
              const char* encoderName, const char* muxerName, int bitrate,
              jobject cancellation, const char** failedStage) {
  AVFormatContext* input = nullptr;
  AVFormatContext* output = nullptr;
  AVCodecContext* decoder = nullptr;
  AVCodecContext* encoder = nullptr;
  AVPacket* packet = nullptr;
  AVFrame* decoded = nullptr;
  AVFrame* encoded = nullptr;
  AVAudioFifo* audioFifo = nullptr;
  AVStream* outputStream = nullptr;
  bool outputOpened = false;
  *failedStage = "open input";
  int result = avformat_open_input(&input, inputPath, nullptr, nullptr);
  if (result < 0) return result;
  *failedStage = "inspect input streams";
  result = avformat_find_stream_info(input, nullptr);
  if (result < 0) goto cleanup;
  {
    const int streamIndex = av_find_best_stream(input, AVMEDIA_TYPE_AUDIO, -1, -1, nullptr, 0);
    if (streamIndex < 0) { result = streamIndex; goto cleanup; }
    AVStream* inputStream = input->streams[streamIndex];
    const AVCodec* decoderCodec = avcodec_find_decoder(inputStream->codecpar->codec_id);
    if (!decoderCodec) { result = AVERROR_DECODER_NOT_FOUND; goto cleanup; }
    decoder = avcodec_alloc_context3(decoderCodec);
    if (!decoder) { result = AVERROR(ENOMEM); goto cleanup; }
    result = avcodec_parameters_to_context(decoder, inputStream->codecpar);
    if (result < 0) goto cleanup;
    *failedStage = "open source decoder";
    result = avcodec_open2(decoder, decoderCodec, nullptr);
    if (result < 0) goto cleanup;

    *failedStage = "find output encoder";
    const AVCodec* encoderCodec = avcodec_find_encoder_by_name(encoderName);
    if (!encoderCodec) { result = AVERROR_ENCODER_NOT_FOUND; goto cleanup; }
    const AVSampleFormat sampleFormat = chooseSampleFormat(encoderCodec);
    if (sampleFormat == AV_SAMPLE_FMT_NONE || !supportedSampleFormat(sampleFormat)) {
      result = AVERROR(EINVAL); goto cleanup;
    }
    const int channels = decoder->ch_layout.nb_channels;
    if (channels < 1 || channels > 2 || decoder->sample_rate < 8000 || decoder->sample_rate > 192000) {
      result = AVERROR(EINVAL); goto cleanup;
    }
    encoder = avcodec_alloc_context3(encoderCodec);
    if (!encoder) { result = AVERROR(ENOMEM); goto cleanup; }
    encoder->sample_rate = decoder->sample_rate;
    encoder->sample_fmt = sampleFormat;
    encoder->bit_rate = static_cast<int64_t>(bitrate) * 1000;
    encoder->time_base = AVRational{1, encoder->sample_rate};
    // PCM WAV decoders can expose a valid mono/stereo channel count with
    // AV_CHANNEL_ORDER_UNSPEC. Encoders such as libmp3lame require a canonical
    // layout; normalize only that unspecified case and preserve explicit layouts.
    if (decoder->ch_layout.order == AV_CHANNEL_ORDER_UNSPEC) {
      av_channel_layout_default(&encoder->ch_layout, channels);
    } else {
      result = av_channel_layout_copy(&encoder->ch_layout, &decoder->ch_layout);
      if (result < 0) goto cleanup;
    }
    if (encoderCodec->id == AV_CODEC_ID_AAC) encoder->profile = AV_PROFILE_AAC_LOW;
    *failedStage = "open output encoder";
    result = avcodec_open2(encoder, encoderCodec, nullptr);
    if (result < 0) goto cleanup;

    *failedStage = "allocate output container";
    audioFifo = av_audio_fifo_alloc(encoder->sample_fmt, channels,
        std::max(encoder->frame_size, 1));
    if (!audioFifo) { result = AVERROR(ENOMEM); goto cleanup; }
    if (encoder->frame_size <= 0 && !(encoderCodec->capabilities & AV_CODEC_CAP_VARIABLE_FRAME_SIZE)) {
      result = AVERROR(EINVAL); goto cleanup;
    }

    result = avformat_alloc_output_context2(&output, nullptr, muxerName, outputPath);
    if (result < 0 || !output) { if (result >= 0) result = AVERROR_UNKNOWN; goto cleanup; }
    outputStream = avformat_new_stream(output, nullptr);
    if (!outputStream) { result = AVERROR(ENOMEM); goto cleanup; }
    outputStream->time_base = encoder->time_base;
    result = avcodec_parameters_from_context(outputStream->codecpar, encoder);
    if (result < 0) goto cleanup;
    if (!(output->oformat->flags & AVFMT_NOFILE)) {
      *failedStage = "open output file";
      result = avio_open(&output->pb, outputPath, AVIO_FLAG_WRITE);
      if (result < 0) goto cleanup;
      outputOpened = true;
    }
    *failedStage = "write output header";
    result = avformat_write_header(output, nullptr);
    if (result < 0) goto cleanup;
    packet = av_packet_alloc();
    decoded = av_frame_alloc();
    encoded = av_frame_alloc();
    if (!packet || !decoded || !encoded) { result = AVERROR(ENOMEM); goto cleanup; }

    int64_t nextPts = 0;
    const bool variableFrameSize = (encoderCodec->capabilities & AV_CODEC_CAP_VARIABLE_FRAME_SIZE) != 0;
    const int fixedFrameSize = encoder->frame_size;
    auto encodeFromFifo = [&](int samples, int available) -> int {
      av_frame_unref(encoded);
      encoded->format = encoder->sample_fmt;
      encoded->sample_rate = encoder->sample_rate;
      encoded->nb_samples = samples;
      if (av_channel_layout_copy(&encoded->ch_layout, &encoder->ch_layout) < 0) return AVERROR(ENOMEM);
      int frameResult = av_frame_get_buffer(encoded, 0);
      if (frameResult < 0) return frameResult;
      frameResult = av_audio_fifo_read(audioFifo,
          reinterpret_cast<void**>(encoded->extended_data), available);
      if (frameResult != available) return frameResult < 0 ? frameResult : AVERROR(EIO);
      if (samples > available) {
        av_samples_set_silence(encoded->extended_data, available, samples - available,
            channels, encoder->sample_fmt);
      }
      encoded->pts = nextPts;
      nextPts += available;
      *failedStage = "send frame to encoder";
      frameResult = encodePackets(encoder, output, outputStream, encoded, failedStage);
      av_frame_unref(encoded);
      return frameResult;
    };
    auto drainFifo = [&](bool final) -> int {
      while (av_audio_fifo_size(audioFifo) > 0) {
        const int available = av_audio_fifo_size(audioFifo);
        int samples = 0;
        if (variableFrameSize) samples = available;
        else if (available >= fixedFrameSize) samples = fixedFrameSize;
        else if (!final) break;
        else if (encoderCodec->capabilities & AV_CODEC_CAP_SMALL_LAST_FRAME) samples = available;
        else samples = fixedFrameSize;
        const int consume = std::min(available, samples);
        const int frameResult = encodeFromFifo(samples, consume);
        if (frameResult < 0) return frameResult;
        if (variableFrameSize) break;
      }
      return 0;
    };
    auto receiveDecoded = [&]() -> int {
      int decodeResult;
      while ((decodeResult = avcodec_receive_frame(decoder, decoded)) >= 0) {
        if (cancelled(env, cancellation)) return AVERROR_EXIT;
        *failedStage = "validate decoded frame";
        if (decoded->ch_layout.nb_channels != channels || decoded->sample_rate != encoder->sample_rate ||
            !supportedSampleFormat(static_cast<AVSampleFormat>(decoded->format))) return AVERROR(EINVAL);
        av_frame_unref(encoded);
        encoded->format = encoder->sample_fmt;
        encoded->sample_rate = encoder->sample_rate;
        encoded->nb_samples = decoded->nb_samples;
        if (av_channel_layout_copy(&encoded->ch_layout, &encoder->ch_layout) < 0) return AVERROR(ENOMEM);
        if ((decodeResult = av_frame_get_buffer(encoded, 0)) < 0) return decodeResult;
        if ((decodeResult = av_frame_make_writable(encoded)) < 0) return decodeResult;
        const bool inputPlanar = av_sample_fmt_is_planar(static_cast<AVSampleFormat>(decoded->format));
        const bool outputPlanar = av_sample_fmt_is_planar(encoder->sample_fmt);
        for (int sample = 0; sample < decoded->nb_samples; ++sample) {
          for (int channel = 0; channel < channels; ++channel) {
            const uint8_t* src = decoded->extended_data[inputPlanar ? channel : 0];
            const int sourceIndex = inputPlanar ? sample : sample * channels + channel;
            uint8_t* dst = encoded->extended_data[outputPlanar ? channel : 0];
            const int targetIndex = outputPlanar ? sample : sample * channels + channel;
            const double value = readSample(src, sourceIndex, static_cast<AVSampleFormat>(decoded->format));
            if (!std::isfinite(value)) return AVERROR(EINVAL);
            writeSample(dst, targetIndex, encoder->sample_fmt, value);
          }
        }
        *failedStage = "buffer converted audio";
        decodeResult = av_audio_fifo_write(audioFifo,
            reinterpret_cast<void**>(encoded->extended_data), encoded->nb_samples);
        av_frame_unref(encoded);
        if (decodeResult != decoded->nb_samples) return decodeResult < 0 ? decodeResult : AVERROR(EIO);
        if ((decodeResult = drainFifo(false)) < 0) return decodeResult;
        av_frame_unref(decoded);
      }
      return decodeResult == AVERROR(EAGAIN) || decodeResult == AVERROR_EOF ? 0 : decodeResult;
    };
    while ((result = av_read_frame(input, packet)) >= 0) {
      if (cancelled(env, cancellation)) { result = AVERROR_EXIT; break; }
      *failedStage = "decode source packets";
      if (packet->stream_index == streamIndex) {
        result = avcodec_send_packet(decoder, packet);
        if (result >= 0) result = receiveDecoded();
      }
      av_packet_unref(packet);
      if (result < 0) break;
    }
    if (result == AVERROR_EOF) result = 0;
    if (result >= 0) {
      *failedStage = "flush source decoder";
      result = avcodec_send_packet(decoder, nullptr);
      if (result >= 0) result = receiveDecoded();
    }
    if (result >= 0) { *failedStage = "drain converted audio"; result = drainFifo(true); }
    if (result >= 0) { *failedStage = "flush output encoder"; result = encodePackets(encoder, output, outputStream, nullptr, failedStage); }
    if (result >= 0) { *failedStage = "write output trailer"; result = av_write_trailer(output); }
  }

cleanup:
  av_packet_free(&packet);
  av_frame_free(&decoded);
  av_frame_free(&encoded);
  av_audio_fifo_free(audioFifo);
  avcodec_free_context(&decoder);
  avcodec_free_context(&encoder);
  if (outputOpened && output && output->pb) avio_closep(&output->pb);
  avformat_free_context(output);
  avformat_close_input(&input);
  return result;
}

}  // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_com_music_aria_download_A5FfmpegTranscoder_nativeHasEncoder(JNIEnv* env, jobject, jstring name) {
  const char* value = env->GetStringUTFChars(name, nullptr);
  if (!value) return JNI_FALSE;
  const bool found = avcodec_find_encoder_by_name(value) != nullptr;
  env->ReleaseStringUTFChars(name, value);
  return found ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_music_aria_download_A5FfmpegTranscoder_nativeTranscode(JNIEnv* env, jobject,
    jstring inputPath, jstring outputPath, jstring encoder, jstring muxer,
    jint bitrateKbps, jobject cancellation) {
  const char* input = env->GetStringUTFChars(inputPath, nullptr);
  const char* output = env->GetStringUTFChars(outputPath, nullptr);
  const char* codec = env->GetStringUTFChars(encoder, nullptr);
  const char* format = env->GetStringUTFChars(muxer, nullptr);
  if (!input || !output || !codec || !format) {
    throwIOException(env, "FFmpeg could not read conversion settings");
  } else {
    const char* failedStage = "initialize";
    const int result = transcode(env, input, output, codec, format, bitrateKbps, cancellation, &failedStage);
    if (env->ExceptionCheck()) {
      // Preserve a cancellation exception from the Kotlin callback.
    } else if (result < 0) {
      throwIOException(env, std::string("FFmpeg conversion failed at ") + failedStage +
          " (encoder=" + codec + ", muxer=" + format + "): " + avMessage(result));
    }
  }
  if (input) env->ReleaseStringUTFChars(inputPath, input);
  if (output) env->ReleaseStringUTFChars(outputPath, output);
  if (codec) env->ReleaseStringUTFChars(encoder, codec);
  if (format) env->ReleaseStringUTFChars(muxer, format);
}
