// SPDX-License-Identifier: GPL-3.0-only
#include <jni.h>

#include <algorithm>
#include <array>
#include <cstdint>
#include <memory>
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
  int ending = SYASR_ENDING_ON;

  ~Speech() {
    if (editor) syasr_postproc_close(editor);
    sym_recording_close(recording);
    sym_aed_close(model);
  }

  bool open(const std::string& dir, bool polish) {
    if (sym_aed_open((dir + "/mandarin.syad").c_str(), &model) != SYM_OK ||
        sym_aed_attach_activity(model, (dir + "/voice.syav").c_str()) != SYM_OK)
      return false;
    if (polish) {
      char error[128]{};
      editor = syasr_postproc_open((dir + "/voice.sypost").c_str(), error, sizeof(error));
      if (!editor) return false;
    }
    return sym_recording_open(model, nullptr, &recording) == SYM_OK;
  }
};

// Drafts and final text share one form, so nothing changes shape on release.
jbyteArray display(JNIEnv* env, const char* text, size_t length, bool spaced, int ending) {
  // Punctuation can grow from one byte to three, and English can gain two spaces.
  std::vector<char> shown(length * 3 + 64);
  auto bytes = syasr_format_dictation(text, spaced, shown.data(), shown.size());
  bytes = syasr_trim_ending(shown.data(), bytes, ending);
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
    JNIEnv* env, jobject, jstring folder, jboolean polish, jboolean spaced, jint ending, jboolean review) {
  const char* path = env->GetStringUTFChars(folder, nullptr);
  if (!path) return 0;
  try {
    std::string dir(path);
    env->ReleaseStringUTFChars(folder, path);
    path = nullptr;
    auto speech = std::make_unique<Speech>();
    if (!speech->open(dir, polish)) return 0;
    speech->spaced = spaced;
    speech->ending = ending;
    if (review) sym_recording_enable_review(speech->recording);
    return reinterpret_cast<jlong>(speech.release());
  } catch (...) {
    if (path) env->ReleaseStringUTFChars(folder, path);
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
  return env->ExceptionCheck() ? nullptr : display(env, utf8.c_str(), utf8.size(), spaced, SYASR_ENDING_ON);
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

extern "C" JNIEXPORT jboolean JNICALL Java_app_songyan_ime_voice_VoiceNative_append(
    JNIEnv* env, jobject, jlong handle, jbyteArray packet, jobject cancelled) try {
  auto& speech = *reinterpret_cast<Speech*>(handle);
  Take take{speech.model, env, cancelled};
  if (!take.bind()) return JNI_FALSE;
  // A completed phrase may take longer than one microphone buffer. Keep
  // Java arrays movable while the decoder runs on this worker thread.
  const jsize bytes = env->GetArrayLength(packet);
  std::array<jbyte, 4096> scratch;
  for (jsize offset = 0; offset < bytes;) {
    const auto n = std::min<jsize>(bytes - offset, scratch.size());
    env->GetByteArrayRegion(packet, offset, n, scratch.data());
    if (env->ExceptionCheck()) return JNI_FALSE;
    const auto* pcm = reinterpret_cast<const uint8_t*>(scratch.data());
    if (sym_recording_append(speech.recording, pcm, n) != SYM_OK) return JNI_FALSE;
    offset += n;
  }
  return JNI_TRUE;
} catch (...) {
  return JNI_FALSE;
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
  return display(env, text.data(), n, speech.spaced, speech.ending);
} catch (...) {
  return nullptr;
}

extern "C" JNIEXPORT jbyteArray JNICALL Java_app_songyan_ime_voice_VoiceNative_finish(
    JNIEnv* env, jobject, jlong handle, jobject cancelled) {
  try {
    auto& speech = *reinterpret_cast<Speech*>(handle);
    Take take{speech.model, env, cancelled};
    if (!take.bind()) return nullptr;
    std::vector<char> text(65536);
    int n = sym_recording_finish(speech.recording, text.data(), text.size() - 1);
    if (n < 0) return nullptr;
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
    return display(env, text.data(), n, speech.spaced, speech.ending);
  } catch (...) {
    return nullptr;
  }
}
