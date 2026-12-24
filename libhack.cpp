#include <jni.h>
#include <android/log.h>
#include <pthread.h>
#include <unistd.h>
#include <cstring>
#include <cstdint>
#include <cstdlib>
#include <sys/socket.h>

#include "includes/socket_server.h"
#include "includes/zk_protocol.h"  // GlobalSock struct.h equivalent — same binary layout

#define LOG_TAG "ZKHack"
#define LOGI(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)

#define MAX_PLAYERS  ZK_MAX_PLAYERS
#define MAX_VEHICLES ZK_MAX_VEHICLES
#define MAX_ITEMS    ZK_MAX_ITEMS
#define MAX_GRENADES ZK_MAX_GRENADES
#define MAX_ZONES    ZK_MAX_ZONES
#define MAX_BOXITEMS ZK_MAX_BOXITEMS

// ─── Global state ─────────────────────────────────────────────────────────────

static Request  g_req;
static Response g_resp;
static bool g_running = false;
static pthread_t g_thread;
static bool g_threadStarted = false;

// ESP visual flags (SettingValue codes)
static bool g_espLine       = false;
static bool g_espBox        = false;
static bool g_espSkeleton   = false;
static bool g_espDistance   = false;
static bool g_espHealth     = false;
static bool g_espName       = false;
static bool g_espHead       = false;
static bool g_espAlert      = false;
static bool g_espWeapon     = false;
static bool g_espGrenade    = false;
static bool g_espVehicle    = false;
static bool g_espItems      = false;
static bool g_espLootbox    = false;
static bool g_ignoreAi      = false;
static bool g_espWeaponIcon = false;

// Memory hack flags (SettingMemory codes)
static bool g_lessRecoil    = false;
static bool g_smallCrosshair= false;
static bool g_aimbot        = false;
static int  g_wideView      = 0;

// Aim flags (SettingAim codes)
static int  g_aimMode       = 0;
static bool g_aimOpen       = false;
static int  g_aimTarget     = 1;
static int  g_aimWhen       = 0;
static int  g_aimBy         = 0;
static bool g_touchAim      = false;
static bool g_ignoreBot     = false;
static bool g_prediction    = false;

// Sliders
static int   g_range        = 300;
static float g_distance     = 300.0f;
static int   g_recoil       = 0;
static int   g_recoil2      = 0;
static int   g_recoil3      = 0;
static float g_bulletSpeed  = 0.0f;
static float g_aimSpeed     = 100.0f;
static float g_smoothness   = 1.0f;
static int   g_touchSize    = 100;
static int   g_touchX       = 0;
static int   g_touchY       = 0;
static float g_radarSize    = 100.0f;
static int   g_screenW      = 1080;
static int   g_screenH      = 2400;

// Skin codes
static int g_skinClothes    = 0;
static int g_skinBag        = 0;
static int g_skinHelmet     = 0;

// ─── Socket server thread ─────────────────────────────────────────────────────

static void buildRequest() {
    memset(&g_req, 0, sizeof(g_req));
    g_req.Mode           = 2; // ESPMode
    g_req.ScreenWidth    = g_screenW;
    g_req.ScreenHeight   = g_screenH;
    g_req.radarSize      = g_radarSize;

    Options& o = g_req.options;
    o.aimbotmode   = g_aimMode;
    o.openState    = g_aimOpen ? 1 : 0;
    o.aimT         = g_aimTarget;
    o.aimingState  = g_aimWhen;
    o.ignoreBot    = g_ignoreBot;
    o.priority     = 0;
    o.pour         = g_touchAim;
    o.aimingRange  = g_range;
    o.aimingDist   = (int)g_distance;
    o.aimingSpeed  = (int)g_aimSpeed;
    o.touchSpeed   = 100;
    o.recCompe     = g_recoil;
    o.recCompe1    = g_recoil2;
    o.recCompe2    = g_recoil3;
    o.aimBullet    = 0;
    o.ignoreAi     = g_ignoreAi;
    o.Smoothing    = g_smoothness;
    o.InputInversion = false;
    o.touchSize    = g_touchSize;
    o.touchX       = g_touchX;
    o.touchY       = g_touchY;
    o.prediction   = g_prediction;

    OtherFeature& f = g_req.otherFeature;
    f.LessRecoil      = g_lessRecoil;
    f.SmallCrosshair  = g_smallCrosshair;
    f.Aimbot          = g_aimbot;
    f.WideView        = g_wideView;
    f.ShowDamage      = false;
    f.clothes         = g_skinClothes;
    f.bag             = g_skinBag;
    f.helmet          = g_skinHelmet;
    f.FastSwitchWeapon= false;
    f.InstantHit      = false;
    f.FastShootInterval = false;
    f.ZeroRecoil      = false;
    f.HitX            = false;
    f.NoShake         = false;
    f.TurboV90        = false;
}

static void* socketThread(void*) {
    while (g_running) {
        if (!SockCreate()) { sleep(1); continue; }
        if (!SockBind())   { SockClose(); sleep(1); continue; }
        if (!SockListen()) { SockClose(); sleep(1); continue; }
        LOGI("Socket server listening...");
        if (!SockAccept()) { SockClose(); sleep(1); continue; }
        LOGI("Client connected");

        // Send init Request so client knows screen dimensions
        Request initReq;
        memset(&initReq, 0, sizeof(initReq));
        initReq.Mode = 1;
        initReq.ScreenWidth  = g_screenW;
        initReq.ScreenHeight = g_screenH;
        SockSend(&initReq, sizeof(initReq));
        SockRecv(&g_resp, sizeof(g_resp));

        while (g_running) {
            buildRequest();
            if (!SockSend(&g_req, sizeof(g_req))) break;
            if (!SockRecv(&g_resp, sizeof(g_resp))) break;
        }
        SockClose();
    }
    return nullptr;
}

// ─── JNI exports ─────────────────────────────────────────────────────────────

extern "C" {

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_getReady(JNIEnv*, jclass, jint w, jint h) {
    g_screenW = w;
    g_screenH = h;
    if (g_running) return;
    g_running = true;
    g_threadStarted = pthread_create(&g_thread, nullptr, socketThread, nullptr) == 0;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_setScreenSize(JNIEnv*, jclass, jint w, jint h) {
    g_screenW = w;
    g_screenH = h;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_stopHack(JNIEnv*, jclass) {
    g_running = false;
    if (g_threadStarted) {
        if (server_sock_fd >= 0) shutdown(server_sock_fd, SHUT_RDWR);
        if (client_conn_fd >= 0) shutdown(client_conn_fd, SHUT_RDWR);
        pthread_join(g_thread, nullptr);
        g_threadStarted = false;
    }
    SockClose();
}

// SettingValue: ESP visibility toggles
// 1=open, 2=Line, 3=Box, 4=Skeleton, 5=Distance, 6=Health,
// 7=Name, 8=Head, 9=Alert, 10=Weapon, 11=Grenade, 12=Vehicle,
// 13=Items, 14=Lootbox, 15=IgnoreAI, 16=WeaponIcon
JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_SettingValue(JNIEnv*, jclass, jint code, jboolean val) {
    bool v = (bool)val;
    switch (code) {
        case 1:  g_aimOpen       = v; break;
        case 2:  g_espLine       = v; break;
        case 3:  g_espBox        = v; break;
        case 4:  g_espSkeleton   = v; break;
        case 5:  g_espDistance   = v; break;
        case 6:  g_espHealth     = v; break;
        case 7:  g_espName       = v; break;
        case 8:  g_espHead       = v; break;
        case 9:  g_espAlert      = v; break;
        case 10: g_espWeapon     = v; break;
        case 11: g_espGrenade    = v; break;
        case 12: g_espVehicle    = v; break;
        case 13: g_espItems      = v; break;
        case 14: g_espLootbox    = v; break;
        case 15: g_ignoreAi      = v; break;
        case 16: g_espWeaponIcon = v; break;
    }
}

// SettingMemory: memory hacks
// 1=LessRecoil, 2=SmallCrosshair, 3=Aimbot, 4=WideView
JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_SettingMemory(JNIEnv*, jclass, jint code, jboolean val) {
    bool v = (bool)val;
    switch (code) {
        case 1: g_lessRecoil     = v; break;
        case 2: g_smallCrosshair = v; break;
        case 3: g_aimbot         = v; break;
        case 4: g_wideView       = v ? 90 : 0; break;
    }
}

// SettingAim: aim options
JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_SettingAim(JNIEnv*, jclass, jint code, jboolean val) {
    bool v = (bool)val;
    switch (code) {
        case 1: g_aimOpen    = v; break;
        case 2: g_touchAim   = v; break;
        case 3: g_ignoreBot  = v; break;
        case 4: g_prediction = v; break;
    }
}

// SkinHack: outfit skin code (0=off, 1-34)
JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_SkinHack(JNIEnv*, jclass, jint code) {
    g_skinClothes = code;
}

// Skinbag: bag skin (0-5)
JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_Skinbag(JNIEnv*, jclass, jint code) {
    g_skinBag = code;
}

// Skinhelmet: helmet skin (0-5)
JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_Skinhelmet(JNIEnv*, jclass, jint code) {
    g_skinHelmet = code;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_Range(JNIEnv*, jclass, jint val) {
    g_range = val;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_distances(JNIEnv*, jclass, jfloat val) {
    g_distance = val;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_recoil(JNIEnv*, jclass, jint val) {
    g_recoil = val;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_recoil2(JNIEnv*, jclass, jint val) {
    g_recoil2 = val;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_recoil3(JNIEnv*, jclass, jint val) {
    g_recoil3 = val;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_Bulletspeed(JNIEnv*, jclass, jfloat val) {
    g_bulletSpeed = val;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_AimingSpeed(JNIEnv*, jclass, jfloat val) {
    g_aimSpeed = val;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_Smoothness(JNIEnv*, jclass, jfloat val) {
    g_smoothness = val;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_TouchSize(JNIEnv*, jclass, jint val) {
    g_touchSize = val;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_TouchPosX(JNIEnv*, jclass, jint val) {
    g_touchX = val;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_TouchPosY(JNIEnv*, jclass, jint val) {
    g_touchY = val;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_WideView(JNIEnv*, jclass, jint val) {
    g_wideView = val;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_Target(JNIEnv*, jclass, jint val) {
    g_aimTarget = val;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_AimWhen(JNIEnv*, jclass, jint val) {
    g_aimWhen = val;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_AimBy(JNIEnv*, jclass, jint val) {
    g_aimBy = val;
}

JNIEXPORT void JNICALL
Java_com_zero_esterfucks_OverlayService_RadarSize(JNIEnv*, jclass, jfloat val) {
    g_radarSize = val;
}

// ─── Data getters (called from canvas draw thread) ───────────────────────────

JNIEXPORT jint JNICALL
Java_com_zero_esterfucks_OverlayService_getPlayerCount(JNIEnv*, jclass) {
    return g_resp.PlayerCount;
}

JNIEXPORT jboolean JNICALL
Java_com_zero_esterfucks_OverlayService_isConnected(JNIEnv*, jclass) {
    return (jboolean)(client_conn_fd >= 0);
}

JNIEXPORT jboolean JNICALL
Java_com_zero_esterfucks_OverlayService_nativeIsReaderActive(JNIEnv*, jclass) {
    return (jboolean)false;
}

JNIEXPORT jboolean JNICALL
Java_com_zero_esterfucks_OverlayService_isInLobby(JNIEnv*, jclass) {
    return (jboolean)g_resp.InLobby;
}

JNIEXPORT jfloat JNICALL
Java_com_zero_esterfucks_OverlayService_getPlayerHealth(JNIEnv*, jclass, jint idx) {
    if (idx < 0 || idx >= MAX_PLAYERS) return 0;
    return g_resp.Players[idx].Health;
}

JNIEXPORT jfloat JNICALL
Java_com_zero_esterfucks_OverlayService_getPlayerDistance(JNIEnv*, jclass, jint idx) {
    if (idx < 0 || idx >= MAX_PLAYERS) return 0;
    return g_resp.Players[idx].Distance;
}

JNIEXPORT jboolean JNICALL
Java_com_zero_esterfucks_OverlayService_isPlayerKnocked(JNIEnv*, jclass, jint idx) {
    if (idx < 0 || idx >= MAX_PLAYERS) return false;
    return (jboolean)g_resp.Players[idx].isKnocked;
}

JNIEXPORT jboolean JNICALL
Java_com_zero_esterfucks_OverlayService_isPlayerBot(JNIEnv*, jclass, jint idx) {
    if (idx < 0 || idx >= MAX_PLAYERS) return false;
    return (jboolean)g_resp.Players[idx].isBot;
}

JNIEXPORT jboolean JNICALL
Java_com_zero_esterfucks_OverlayService_isPlayerVisible(JNIEnv*, jclass, jint idx) {
    if (idx < 0 || idx >= MAX_PLAYERS) return false;
    return (jboolean)g_resp.Players[idx].isVisible;
}

JNIEXPORT jstring JNICALL
Java_com_zero_esterfucks_OverlayService_getPlayerName(JNIEnv* env, jclass, jint idx) {
    if (idx < 0 || idx >= MAX_PLAYERS) return env->NewStringUTF("");
    return env->NewStringUTF(g_resp.Players[idx].PlayerNameByte);
}

// Head screen position (x, y) packed as float[2] via float[]
JNIEXPORT jfloatArray JNICALL
Java_com_zero_esterfucks_OverlayService_getHeadPos(JNIEnv* env, jclass, jint idx) {
    jfloatArray arr = env->NewFloatArray(2);
    if (idx < 0 || idx >= MAX_PLAYERS) return arr;
    float v[2] = { g_resp.Players[idx].Bone.head.x, g_resp.Players[idx].Bone.head.y };
    env->SetFloatArrayRegion(arr, 0, 2, v);
    return arr;
}

JNIEXPORT jfloatArray JNICALL
Java_com_zero_esterfucks_OverlayService_getRootPos(JNIEnv* env, jclass, jint idx) {
    jfloatArray arr = env->NewFloatArray(2);
    if (idx < 0 || idx >= MAX_PLAYERS) return arr;
    float v[2] = { g_resp.Players[idx].Bone.root.x, g_resp.Players[idx].Bone.root.y };
    env->SetFloatArrayRegion(arr, 0, 2, v);
    return arr;
}

// Bone array: 17 bones x 2 floats
JNIEXPORT jfloatArray JNICALL
Java_com_zero_esterfucks_OverlayService_getBones(JNIEnv* env, jclass, jint idx) {
    jfloatArray arr = env->NewFloatArray(34);
    if (idx < 0 || idx >= MAX_PLAYERS) return arr;
    PlayerBone& b = g_resp.Players[idx].Bone;
    float v[34] = {
        b.head.x,b.head.y, b.neck.x,b.neck.y, b.cheast.x,b.cheast.y,
        b.pelvis.x,b.pelvis.y,
        b.lSh.x,b.lSh.y, b.rSh.x,b.rSh.y,
        b.lElb.x,b.lElb.y, b.rElb.x,b.rElb.y,
        b.lWr.x,b.lWr.y, b.rWr.x,b.rWr.y,
        b.lTh.x,b.lTh.y, b.rTh.x,b.rTh.y,
        b.lKn.x,b.lKn.y, b.rKn.x,b.rKn.y,
        b.lAn.x,b.lAn.y, b.rAn.x,b.rAn.y,
        b.root.x,b.root.y
    };
    env->SetFloatArrayRegion(arr, 0, 34, v);
    return arr;
}

JNIEXPORT jboolean JNICALL
Java_com_zero_esterfucks_OverlayService_hasBones(JNIEnv*, jclass, jint idx) {
    if (idx < 0 || idx >= MAX_PLAYERS) return false;
    return (jboolean)g_resp.Players[idx].Bone.isBone;
}

JNIEXPORT jfloat JNICALL
Java_com_zero_esterfucks_OverlayService_getFOV(JNIEnv*, jclass) {
    return g_resp.fov;
}

} // extern "C"
