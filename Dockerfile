# ============================================================
#  Android build image: compiles the APK without Android Studio.
#
#  Usage (from the repo root):
#    docker build -t yoice-android-build .
#    docker run --rm \
#      -v "$(pwd)":/project \
#      -v gradle-cache:/root/.gradle \
#      -v android-debug-keystore:/root/.android \
#      yoice-android-build
#
#  The android-debug-keystore volume is required for a stable debug signing
#  key across builds: without it, each run generates a new random key and
#  Android refuses to install an update over a previous install (forces an
#  uninstall, losing your downloaded model/history).
#
#  Output:
#    - APK: app/build/outputs/apk/debug/app-debug.apk
#    - The Gradle wrapper (gradlew + gradle-wrapper.jar) is also generated
#      in this directory for later use outside Docker.
#
#  The first build downloads Gradle, the Android 34 SDK, and all
#  dependencies (~1 GB). Later builds reuse the "gradle-cache" volume and
#  are much faster.
# ============================================================

FROM eclipse-temurin:17-jdk

# --- Environment variables ---
ENV ANDROID_SDK_ROOT=/opt/android-sdk
ENV ANDROID_HOME=/opt/android-sdk
ENV GRADLE_VERSION=8.4
ENV CMDLINE_TOOLS_VERSION=11076708

ENV PATH="/opt/gradle-${GRADLE_VERSION}/bin:${ANDROID_SDK_ROOT}/cmdline-tools/latest/bin:${ANDROID_SDK_ROOT}/platform-tools:${PATH}"

# --- System tools ---
RUN apt-get update && apt-get install -y --no-install-recommends \
        unzip \
        wget \
        curl \
    && rm -rf /var/lib/apt/lists/*

# --- Gradle (used to generate the wrapper, then to build) ---
RUN curl -fsSL "https://services.gradle.org/distributions/gradle-${GRADLE_VERSION}-bin.zip" -o /tmp/gradle.zip \
    && unzip -q /tmp/gradle.zip -d /opt \
    && rm /tmp/gradle.zip

# --- Android command line tools ---
RUN mkdir -p "${ANDROID_SDK_ROOT}/cmdline-tools" \
    && curl -fsSL "https://dl.google.com/android/repository/commandlinetools-linux-${CMDLINE_TOOLS_VERSION}_latest.zip" -o /tmp/cmdline.zip \
    && unzip -q /tmp/cmdline.zip -d /tmp/cmdline \
    && mv /tmp/cmdline/cmdline-tools "${ANDROID_SDK_ROOT}/cmdline-tools/latest" \
    && rm -rf /tmp/cmdline /tmp/cmdline.zip

# --- Accept licenses and install required SDK packages ---
RUN yes | sdkmanager --licenses > /dev/null \
    && sdkmanager "platform-tools" "platforms;android-34" "build-tools;34.0.0"

WORKDIR /project

# --- Generate the Gradle wrapper (gradlew + jar), then build the debug APK ---
ENTRYPOINT ["/bin/sh", "-c", "gradle wrapper --gradle-version $GRADLE_VERSION && chmod +x gradlew && exec ./gradlew assembleDebug --no-daemon"]
