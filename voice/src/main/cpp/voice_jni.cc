// SPDX-License-Identifier: GPL-3.0-only
#include <jni.h>

#include <algorithm>
#include <array>
#include <cstdint>
#include <cstdio>
#include <memory>
#include <new>
#include <string>
#include <vector>

#include "songyan_asr.h"
#include "songyan_dictation.h"

namespace {

struct Speech {
  sym_aed* model = nullptr;
  sym_recording* recording = nullptr;
  syasr_postproc_t* editor = nullptr;
  bool spaced = false;

  ~Speech() {
    if (editor) syasr_postproc_close(editor);
    sym_recording_close(recording);
    sym_aed_close(model);
  }

  int open(const std::string& dir, bool polish) {
    int rc = sym_aed_open((dir + "/mandarin.syad").c_str(), &model);
    if (rc != SYM_OK) return rc;
    rc = sym_aed_attach_activity(model, (dir + "/voice.syav").c_str());
    if (rc != SYM_OK) return rc;
    if (polish) {
      char error[128]{};
      editor = syasr_postproc_open((dir + "/voice.sypost").c_str(), error, sizeof(error));
      if (!editor) {
        // Optional post-processor failed to open: continue with unpolished dictation.
        std::fprintf(stderr, "songyan_voice: voice.sypost unavailable (%s), continuing unpolished\n", error);
      }
    }
    return sym_recording_open(model, nullptr, &recording);
  }
};

void writeStatus(JNIEnv* env, jintArray status, int code) {
  if (!status || env->GetArrayLength(status) < 1) return;
  const jint value = static_cast<jint>(code);
  env->SetIntArrayRegion(status, 0, 1, &value);
}

// Drafts and final text share one form, so nothing changes shape on release.
jbyteArray display(JNIEnv* env, const char* text, size_t length, bool spaced) {
  // Punctuation can grow from one byte to three, and English can gain two spaces.
  std::vector<char> shown(length * 3 + 64);
  const auto bytes = syasr_format_dictation(text, spaced, shown.data(), shown.size());
  // JNI modified UTF-8 cannot represent four-byte Unicode characters directly.
  auto out = env->NewByteArray(static_cast<jsize>(bytes));
  if (out && bytes) env->SetByteArrayRegion(out, 0, static_cast<jsize>(bytes), reinterpret_cast<jbyte*>(shown.data()));
  return out;
}

// The synchronous decoder polls on this JNI thread. Kotlin owns the job and
// the native handle never has to outlive a concurrent cancel callback.
struct Take {
  sym_aed* model;
  JNIEnv* env;
  jobject cancelled;
  const sym_recording* speculative = nullptr;
  jmethodID poll = nullptr;

  bool bind() {
    const auto type = env->GetObjectClass(cancelled);
    if (!type) return false;
    poll = speculative ? env->GetMethodID(type, "test", "(I)Z")
                       : env->GetMethodID(type, "getAsBoolean", "()Z");
    if (!poll) return false;
    sym_aed_set_cancel_check(model, check, this);
    return true;
  }

  static int check(void* ptr) {
    auto& take = *static_cast<Take*>(ptr);
    const auto stop = take.speculative
        ? take.env->CallBooleanMethod(take.cancelled, take.poll,
                                     jint(sym_recording_required_samples(take.speculative)))
        : take.env->CallBooleanMethod(take.cancelled, take.poll);
    return stop || take.env->ExceptionCheck();
  }

  ~Take() { sym_aed_set_cancel_check(model, nullptr, nullptr); }
};

}  // namespace

extern "C" JNIEXPORT jlong JNICALL Java_app_songyan_ime_voice_VoiceNative_open(
    JNIEnv* env, jobject, jstring folder, jboolean polish, jboolean spaced, jboolean review, jintArray status) {
  writeStatus(env, status, SYM_INVALID);
  const char* path = env->GetStringUTFChars(folder, nullptr);
  if (!path) return 0;
  try {
    std::string dir(path);
    env->ReleaseStringUTFChars(folder, path);
    path = nullptr;
    auto speech = std::make_unique<Speech>();
    const int rc = speech->open(dir, polish);
    writeStatus(env, status, rc);
    if (rc != SYM_OK) return 0;
    speech->spaced = spaced;
    if (review) sym_recording_enable_review(speech->recording);
    return reinterpret_cast<jlong>(speech.release());
  } catch (const std::bad_alloc&) {
    if (path) env->ReleaseStringUTFChars(folder, path);
    writeStatus(env, status, SYM_MEMORY);
    return 0;
  } catch (...) {
    if (path) env->ReleaseStringUTFChars(folder, path);
    writeStatus(env, status, SYM_INVALID);
    return 0;
  }
}

extern "C" JNIEXPORT void JNICALL Java_app_songyan_ime_voice_VoiceNative_close(
    JNIEnv*, jobject, jlong handle) {
  delete reinterpret_cast<Speech*>(handle);
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_app_songyan_ime_voice_VoiceNative_format(
    JNIEnv* env, jobject, jbyteArray text, jboolean spaced) try {
  const auto length = env->GetArrayLength(text);
  std::string utf8(length, '\0');
  env->GetByteArrayRegion(text, 0, length, reinterpret_cast<jbyte*>(utf8.data()));
  return env->ExceptionCheck() ? nullptr : display(env, utf8.c_str(), utf8.size(), spaced);
} catch (...) {
  return nullptr;
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_app_songyan_ime_voice_VoiceNative_review(
    JNIEnv* env, jobject, jlong handle, jbyteArray text) {
  try {
    auto& speech = *reinterpret_cast<Speech*>(handle);
    const auto length = env->GetArrayLength(text);
    std::vector<char> utf8(length);
    env->GetByteArrayRegion(text, 0, length, reinterpret_cast<jbyte*>(utf8.data()));
    if (env->ExceptionCheck()) return nullptr;
    std::vector<char> json(65536);
    const int n = sym_recording_review(speech.recording, utf8.data(), utf8.size(), json.data(), json.size());
    if (n <= 2) return nullptr;
    auto out = env->NewByteArray(n);
    if (out) env->SetByteArrayRegion(out, 0, n, reinterpret_cast<jbyte*>(json.data()));
    return out;
  } catch (...) {
    return nullptr;
  }
}

extern "C" JNIEXPORT jint JNICALL Java_app_songyan_ime_voice_VoiceNative_append(
    JNIEnv* env, jobject, jlong handle, jbyteArray packet, jobject cancelled) try {
  auto& speech = *reinterpret_cast<Speech*>(handle);
  Take take{speech.model, env, cancelled};
  if (!take.bind()) return SYM_INVALID;
  // A completed phrase may take longer than one microphone buffer. Keep
  // Java arrays movable while the decoder runs on this worker thread.
  const jsize bytes = env->GetArrayLength(packet);
  std::array<jbyte, 4096> scratch;
  for (jsize offset = 0; offset < bytes;) {
    const auto n = std::min<jsize>(bytes - offset, scratch.size());
    env->GetByteArrayRegion(packet, offset, n, scratch.data());
    if (env->ExceptionCheck()) return SYM_INVALID;
    const auto* pcm = reinterpret_cast<const uint8_t*>(scratch.data());
    const int rc = sym_recording_append(speech.recording, pcm, n);
    if (rc != SYM_OK) return rc;
    offset += n;
  }
  return SYM_OK;
} catch (const std::bad_alloc&) {
  return SYM_MEMORY;
} catch (...) {
  return SYM_INVALID;
}

// The live caption has a shorter lifetime than the take. Releasing the
// button interrupts this pass, then finish uses the ordinary cancellation job.
extern "C" JNIEXPORT jbyteArray JNICALL Java_app_songyan_ime_voice_VoiceNative_preview(
    JNIEnv* env, jobject, jlong handle, jobject stopped) try {
  auto& speech = *reinterpret_cast<Speech*>(handle);
  Take take{speech.model, env, stopped, speech.recording};
  if (!take.bind()) return nullptr;
  std::array<char, 8192> text;
  const int n = sym_recording_preview(speech.recording, text.data(), text.size() - 1);
  if (n <= 0) return nullptr;
  text[n] = 0;
  return display(env, text.data(), n, speech.spaced);
} catch (...) {
  return nullptr;
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_app_songyan_ime_voice_VoiceNative_finish(
    JNIEnv* env, jobject, jlong handle, jobject cancelled, jintArray status) {
  writeStatus(env, status, SYM_INVALID);
  try {
    auto& speech = *reinterpret_cast<Speech*>(handle);
    Take take{speech.model, env, cancelled};
    if (!take.bind()) return nullptr;
    std::vector<char> text(65536);
    int n = sym_recording_finish(speech.recording, text.data(), text.size() - 1);
    if (n < 0) {
      writeStatus(env, status, n);
      return nullptr;
    }
    text[n] = 0;
    if (speech.editor && n > 0) {
      std::vector<char> edited(text.size() * 2);
      const auto length = syasr_postproc_apply(nullptr, speech.editor, text.data(),
                                                edited.data(), edited.size());
      if (length && length < edited.size() - 1) {
        n = static_cast<int>(length);
        text.swap(edited);
      }
    }
    writeStatus(env, status, SYM_OK);
    return display(env, text.data(), n, speech.spaced);
  } catch (const std::bad_alloc&) {
    writeStatus(env, status, SYM_MEMORY);
    return nullptr;
  } catch (...) {
    writeStatus(env, status, SYM_INVALID);
    return nullptr;
  }
}
