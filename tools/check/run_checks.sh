#!/usr/bin/env bash
# Reproducible checks that need no Android SDK or Gradle:
#   1) type-checks the whole app against android.jar
#   2) runs pure-logic tests (time parsing, emotion tags, chunking) and voice-command routing tests
# Needs: java 17+, curl, unzip. Downloads kotlinc + android.jar from GitHub on first run.
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"; SRC="$HERE/../../app/src/main/java/com/pixel/companion"; W="${TMPDIR:-/tmp}/pixel-check"
mkdir -p "$W" && cd "$W"
[ -d kotlinc ] || { curl -sL -o k.zip https://github.com/JetBrains/kotlin/releases/download/v1.9.24/kotlin-compiler-1.9.24.zip && unzip -q k.zip; }
[ -f android.jar ] || curl -sL -o android.jar https://raw.githubusercontent.com/Sable/android-platforms/master/android-33/android.jar
export PATH="$W/kotlinc/bin:$PATH"
cat > stubs.kt <<'S'
package org.vosk
class LogLevel { companion object { val WARNINGS = 0 } }
class LibVosk { companion object { @JvmStatic fun setLogLevel(l: Int) {} } }
class Model(path: String) : java.io.Closeable { override fun close() {} }
class Recognizer(m: Model?, rate: Float, grammar: String) : java.io.Closeable { override fun close() {} }
S
cat > stubs3.kt <<'S'
package org.vosk.android
interface RecognitionListener { fun onPartialResult(hypothesis: String?); fun onResult(hypothesis: String?); fun onFinalResult(hypothesis: String?); fun onError(exception: Exception?); fun onTimeout() }
class SpeechService(r: org.vosk.Recognizer, rate: Float) { fun startListening(l: RecognitionListener): Boolean = true; fun stop(): Boolean = true; fun shutdown() {} }
S
cat > stubs2.kt <<'S'
package androidx.security.crypto
import android.content.Context
import android.content.SharedPreferences
object MasterKeys { val AES256_GCM_SPEC: Any = Any(); fun getOrCreate(s: Any): String = "k" }
object EncryptedSharedPreferences { enum class PrefKeyEncryptionScheme { AES256_SIV }; enum class PrefValueEncryptionScheme { AES256_GCM }
  fun create(n: String, a: String, c: Context, x: PrefKeyEncryptionScheme, y: PrefValueEncryptionScheme): SharedPreferences = c.getSharedPreferences(n, 0) }
S
echo "== 1. type-check whole app against Android API 33"
kotlinc -nowarn -jvm-target 17 -classpath android.jar stubs.kt stubs2.kt stubs3.kt "$SRC"/*.kt -d out_app && echo "type-check OK"
echo "== 2. pure logic + router tests"
kotlinc -nowarn -jvm-target 17 -classpath android.jar:out_app "$HERE/RouterCheck.kt" "$HERE/PureLogicCheck.kt" -d out_t 2>&1 | grep -v "^warning" || true
CP="out_app:out_t:android.jar:$(ls kotlinc/lib/kotlin-stdlib.jar)"
java -cp "$CP" RouterCheckKt
java -cp "$CP" PureLogicCheckKt
