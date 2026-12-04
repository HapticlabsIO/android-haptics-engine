// Byte arrays passed through JNI

#ifndef HAPTICSENGINE_JNI_BYTES_HPP
#define HAPTICSENGINE_JNI_BYTES_HPP

#include <jni.h>

#include <cstdint>
#include <vector>

/**
 * @return A copy of the bytes of array, so that nothing of it is left to
 * release
 */
inline std::vector<std::uint8_t>
toBytes (JNIEnv *env, jbyteArray array)
{
  std::vector<std::uint8_t> bytes (env->GetArrayLength (array));
  env->GetByteArrayRegion (array, 0, static_cast<jsize> (bytes.size ()),
                           reinterpret_cast<jbyte *> (bytes.data ()));
  return bytes;
}

#endif
