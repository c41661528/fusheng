// The native half of DiscordPresence.java. Every function here is called on that class's one worker thread.
#include <android/log.h>
#include <jni.h>

#include <memory>
#include <optional>
#include <string>
#include <utility>

#define DISCORDPP_IMPLEMENTATION
#include "discordpp.h"

namespace {

std::shared_ptr<discordpp::Client> client;
std::optional<std::string> appName;
std::string outcome;
bool hasOutcome = false;
int serial = 0;     // only the newest update's outcome counts

std::optional<std::string> text(JNIEnv *env, jbyteArray a) {
    if (a == nullptr) return std::nullopt;
    std::string s(static_cast<size_t>(env->GetArrayLength(a)), '\0');
    env->GetByteArrayRegion(a, 0, static_cast<jsize>(s.size()), reinterpret_cast<jbyte *>(&s[0]));
    return s;
}

}  // namespace

extern "C" JNIEXPORT void JNICALL
Java_tw_colin_shengjing_DiscordPresence_nativeStart(JNIEnv *env, jclass, jlong appId, jbyteArray jName) {
    if (client) return;
    appName = text(env, jName);
    client = std::make_shared<discordpp::Client>();
    client->AddLogCallback([](std::string message, discordpp::LoggingSeverity) {
        __android_log_print(ANDROID_LOG_WARN, "FuShengDiscord", "sdk: %s", message.c_str());
    }, discordpp::LoggingSeverity::Warning);
    client->SetApplicationId(static_cast<uint64_t>(appId));
}

extern "C" JNIEXPORT void JNICALL
Java_tw_colin_shengjing_DiscordPresence_nativeShow(JNIEnv *env, jclass, jbyteArray jTitle, jbyteArray jArtist,
                                                   jbyteArray jAlbum, jbyteArray jImage, jlong start, jlong end) {
    if (!client) return;
    const std::optional<std::string> title = text(env, jTitle), artist = text(env, jArtist), album = text(env, jAlbum);

    discordpp::Activity activity;
    activity.SetType(discordpp::ActivityTypes::Listening);
    if (appName) activity.SetName(*appName);        // on Android it says "Game" otherwise
    if (title) {
        activity.SetDetails(*title);
        activity.SetStatusDisplayType(discordpp::StatusDisplayTypes::Details);  // the song, not the app, in the member list
    }
    if (artist) activity.SetState(*artist);
    discordpp::ActivityAssets assets;
    assets.SetLargeImage(text(env, jImage));
    assets.SetLargeText(album);
    activity.SetAssets(assets);
    discordpp::ActivityTimestamps times;
    times.SetStart(static_cast<uint64_t>(start));
    if (end > 0) times.SetEnd(static_cast<uint64_t>(end));
    activity.SetTimestamps(times);

    const int mine = ++serial;
    client->UpdateRichPresence(std::move(activity), [mine](discordpp::ClientResult result) {
        if (mine != serial) return;
        hasOutcome = true;
        outcome = result.Successful() ? std::string() : std::string(result.ToString());
    });
}

extern "C" JNIEXPORT void JNICALL
Java_tw_colin_shengjing_DiscordPresence_nativeClear(JNIEnv *, jclass) {
    ++serial;
    hasOutcome = false;
    if (client) client->ClearRichPresence();
}

extern "C" JNIEXPORT jstring JNICALL
Java_tw_colin_shengjing_DiscordPresence_nativePump(JNIEnv *env, jclass) {
    discordpp::RunCallbacks();
    if (!hasOutcome) return nullptr;
    hasOutcome = false;
    return env->NewStringUTF(outcome.c_str());
}
