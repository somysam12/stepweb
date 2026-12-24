/**
 * liblust.cpp — in-game memory reader, built as liblust.so
 *
 * This library is loaded INTO the game process (com.zero.esterfucks:p1 = BGMI)
 * via AppLifecycleCallback.beforeApplicationOnCreate.  Running inside the game
 * process means ALL memory reads are self-reads — process_vm_readv(getpid(), ...)
 * always succeeds with no ptrace / Yama restriction.
 *
 * Socket role: CLIENT — connects to the \0XARG server in libesterr.so (host process).
 * Protocol: receive length-prefixed Request, build Response from game memory, send it.
 */

#include "INCLUDE/struct.h"      // Response, PlayerData, PlayerBone, Request, etc.
#include "INCLUDE/CameraView.h"
#include "INCLUDE/Offsets2.h"
#include "INCLUDE/Offsets.h"
#include "INCLUDE/AimTouch.hpp"

#include <pthread.h>
#include <unistd.h>
#include <cstdio>
#include <cstdarg>
#include <cstring>
#include <ctime>
#include <cerrno>
#include <cstdlib>
#include <sys/socket.h>
#include <sys/un.h>
#include <arpa/inet.h>
#include <android/log.h>
#include <jni.h>

// ── File logger (same ZeroFail.txt as Java side) ─────────────────────────────
static void grso_log(const char* fmt, ...) {
    FILE* f = fopen("/storage/emulated/0/Download/ZeroFail.txt", "a");
    if (!f) f = fopen("/sdcard/Download/ZeroFail.txt", "a");
    if (!f) return;
    time_t t = time(nullptr);
    struct tm tm_info;
    localtime_r(&t, &tm_info);
    char ts[32];
    strftime(ts, sizeof(ts), "%m-%d %H:%M:%S.000", &tm_info);
    fprintf(f, "%s | [grso] ", ts);
    va_list ap;
    va_start(ap, fmt);
    vfprintf(f, fmt, ap);
    va_end(ap);
    fputc('\n', f);
    fclose(f);
}

// ── Socket client (connects to libesterr.so server on \0XARG) ──────────────────
#define GRSO_SOCKET_NAME "XARG"   // abstract socket, prepend \0
static int g_sock = -1;

static bool grso_connect() {
    g_sock = socket(AF_UNIX, SOCK_STREAM, 0);
    if (g_sock < 0) return false;
    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    addr.sun_path[0] = '\0';
    memcpy(addr.sun_path + 1, GRSO_SOCKET_NAME, 4); // "XARG"
    // addrlen = sizeof(sa_family_t) + 1 (\0) + 4 (XARG) = 2 + 5 = 7
    if (connect(g_sock, (struct sockaddr*)&addr, 7) == 0)
        return true;
    close(g_sock);
    g_sock = -1;
    return false;
}

static bool grso_send_raw(const void* data, size_t len) {
    const char* p = (const char*)data;
    while (len > 0) {
        ssize_t n;
        do { n = write(g_sock, p, len); } while (n == -1 && errno == EINTR);
        if (n <= 0) { close(g_sock); g_sock = -1; return false; }
        p += n; len -= n;
    }
    return true;
}

static bool grso_recv_raw(void* data, size_t len) {
    char* p = (char*)data;
    while (len > 0) {
        ssize_t n;
        do { n = read(g_sock, p, len); } while (n == -1 && errno == EINTR);
        if (n <= 0) { close(g_sock); g_sock = -1; return false; }
        p += n; len -= n;
    }
    return true;
}

// Length-prefixed send: uint32_t (network order) + data
static bool grso_send(const void* data, uint32_t len) {
    uint32_t nlen = htonl(len);
    return grso_send_raw(&nlen, 4) && grso_send_raw(data, len);
}

// Length-prefixed recv: read uint32_t length then data into fixed buffer
static bool grso_recv(void* data, uint32_t expectedLen) {
    uint32_t nlen = 0;
    if (!grso_recv_raw(&nlen, 4)) return false;
    uint32_t len = ntohl(nlen);
    if (len != expectedLen) {
        // drain and bail
        char dummy[32]; size_t drain = len;
        while (drain > 0) {
            size_t chunk = drain < sizeof(dummy) ? drain : sizeof(dummy);
            if (!grso_recv_raw(dummy, chunk)) return false;
            drain -= chunk;
        }
        return false;
    }
    return grso_recv_raw(data, len);
}

// ── Game memory helpers (self-contained; not shared with libesterr.so) ─────────

// getNameByte() yields "82:79:66:..." (UTF-16 code units, colon separated); decode to UTF-8.
static void decodeNameCodes(const char* enc, char* out, size_t cap) {
    size_t o = 0;
    const char* p = enc;
    while (*p && o + 4 < cap) {
        int v = atoi(p);
        if (v > 0) {
            if (v < 0x80) out[o++] = (char)v;
            else if (v < 0x800) { out[o++] = (char)(0xC0 | (v >> 6)); out[o++] = (char)(0x80 | (v & 0x3F)); }
            else { out[o++] = (char)(0xE0 | (v >> 12)); out[o++] = (char)(0x80 | ((v >> 6) & 0x3F)); out[o++] = (char)(0x80 | (v & 0x3F)); }
        }
        while (*p && *p != ':') p++;
        if (*p == ':') p++;
    }
    out[o] = '\0';
}

// Camera-space components of a world point: right (X), up (Y), forward depth (Z).
static void viewSpace(const CameraView& cv, Vec3 w, float& right, float& up, float& fwd) {
    FMatrix m = RotToMatrix(cv.Rotation);
    Vec3 ax(m.M[0][0], m.M[0][1], m.M[0][2]);
    Vec3 ay(m.M[1][0], m.M[1][1], m.M[1][2]);
    Vec3 az(m.M[2][0], m.M[2][1], m.M[2][2]);
    Vec3 d = w - cv.Location;
    right = Vec3::Dot(d, ay);
    up    = Vec3::Dot(d, az);
    fwd   = Vec3::Dot(d, ax);
}

static struct Vec2 GetBonePosGRSO(uintptr_t pBase, int boneIdx, CameraView& cv) {
    uintptr_t boneAddr = getA(pBase + OffsetsAll64::Mesh);
    struct D3DMatrix baseMatrix = getOMatrix(boneAddr + OffsetsAll64::FixAttachInfoList + 0x10);
    boneAddr = getA(boneAddr + OffsetsAll64::StaticMesh);
    struct D3DMatrix oMatrix = getOMatrix(boneAddr + boneIdx * 48);
    return World2ScreenMain(cv, mat2Cord(oMatrix, baseMatrix));
}

static Vec3 GetBoneFromIdxGRSO(uintptr_t actor, int idx) {
    uintptr_t boneAddr = getA(actor + OffsetsAll64::Mesh);
    struct D3DMatrix baseMatrix = getOMatrix(boneAddr + OffsetsAll64::FixAttachInfoList + 0x10);
    boneAddr = getA(boneAddr + OffsetsAll64::StaticMesh);
    struct D3DMatrix oMatrix = getOMatrix(boneAddr + idx * 48);
    return mat2Cord(oMatrix, baseMatrix);
}

// ── Aimbot ──────────────────────────────────────────────────────────────────
// Same math as the reference: angles from camera to target (UE: positive
// pitch = look up), per-frame step = clamp(delta, +-25 deg) * speed / smooth.
static const float kR2D = 180.0f / 3.14159265f;
static float clampf(float v, float lo, float hi) { return v < lo ? lo : (v > hi ? hi : v); }
static float wrap180(float a) {
    while (a > 180.f) a -= 360.f;
    while (a < -180.f) a += 360.f;
    return a;
}

// Aim point in world space. Head = bone 6; chest = bone 5 (train 4);
// legs = midpoint of the knees (default 54/58, metro 20/23, train 56/60).
static Vec3 aimTargetPos(uintptr_t pBase, int aimT, bool isTrain, bool isMetro) {
    if (aimT == 0) return GetBoneFromIdxGRSO(pBase, 6);
    if (aimT == 1) return GetBoneFromIdxGRSO(pBase, isTrain ? 4 : 5);
    int kl = isTrain ? 56 : (isMetro ? 20 : 54);
    int kr = isTrain ? 60 : (isMetro ? 23 : 58);
    Vec3 a = GetBoneFromIdxGRSO(pBase, kl);
    Vec3 b = GetBoneFromIdxGRSO(pBase, kr);
    return Vec3((a.X + b.X) * 0.5f, (a.Y + b.Y) * 0.5f, (a.Z + b.Z) * 0.5f);
}

static void aimAngles(Vec3 cam, Vec3 tgt, float& pitch, float& yaw) {
    float dx = tgt.X - cam.X, dy = tgt.Y - cam.Y, dz = tgt.Z - cam.Z;
    float hyp = sqrtf(dx * dx + dy * dy);
    pitch = atan2f(dz, hyp) * kR2D;
    yaw   = atan2f(dy, dx) * kR2D;
}

// Moves the local PlayerController's ControlRotation toward the target.
// Returns false (and writes nothing) if the value read there is not a sane angle.
static bool applyAimRotation(uintptr_t pc, Vec3 cam, Vec3 tgt, float speedPct, float smooth,
                             float& outCurP, float& outCurY, float& outWantP, float& outWantY) {
    uintptr_t cr = pc + OffsetsAll64::ControlRotation;
    float curP = getF(cr), curY = getF(cr + 4);
    aimAngles(cam, tgt, outWantP, outWantY);
    outCurP = curP; outCurY = curY;
    if (!(curP > -180.f && curP < 180.f) || !(curY > -360.f && curY < 360.f))
        return false;   // offset/layout mismatch: never write garbage

    float dP = clampf(outWantP - curP, -25.f, 25.f);
    float dY = clampf(wrap180(outWantY - curY), -25.f, 25.f);
    float k  = (speedPct / 100.0f) / (smooth < 1.0f ? 1.0f : smooth);
    float nP = clampf(curP + dP * k, -75.f, 75.f);
    float nY = curY + dY * k;
    vm_writev(cr,     &nP, sizeof(nP));
    vm_writev(cr + 4, &nY, sizeof(nY));
    return true;
}

static PlayerBone GetPlayerBoneGRSO(uintptr_t pBase, CameraView& cv, bool isTrain, bool isMetro) {
    PlayerBone b;
    b.isBone = true;
    int bones[16] = {6, 5, 5, 1, 12, 33, 13, 34, 14, 35, 53, 57, 54, 58, 55, 59};
    if (isMetro) {
        int m[16] = {6, 5, 5, 1, 8, 14, 9, 15, 10, 16, 19, 22, 20, 23, 21, 24};
        memcpy(bones, m, sizeof(bones));
    } else if (isTrain) {
        int t[16] = {6, 5, 4, 1, 14, 35, 15, 36, 16, 37, 55, 59, 56, 60, 57, 61};
        memcpy(bones, t, sizeof(bones));
    }
    b.head   = GetBonePosGRSO(pBase, bones[0],  cv);
    b.neck   = GetBonePosGRSO(pBase, bones[1],  cv);
    b.cheast = GetBonePosGRSO(pBase, bones[2],  cv);
    b.pelvis = GetBonePosGRSO(pBase, bones[3],  cv);
    b.lSh    = GetBonePosGRSO(pBase, bones[4],  cv);
    b.rSh    = GetBonePosGRSO(pBase, bones[5],  cv);
    b.lElb   = GetBonePosGRSO(pBase, bones[6],  cv);
    b.rElb   = GetBonePosGRSO(pBase, bones[7],  cv);
    b.lWr    = GetBonePosGRSO(pBase, bones[8],  cv);
    b.rWr    = GetBonePosGRSO(pBase, bones[9],  cv);
    b.lTh    = GetBonePosGRSO(pBase, bones[10], cv);
    b.rTh    = GetBonePosGRSO(pBase, bones[11], cv);
    b.lKn    = GetBonePosGRSO(pBase, bones[12], cv);
    b.rKn    = GetBonePosGRSO(pBase, bones[13], cv);
    b.lAn    = GetBonePosGRSO(pBase, bones[14], cv);
    b.rAn    = GetBonePosGRSO(pBase, bones[15], cv);
    b.root   = Vec2{(b.lAn.X + b.rAn.X) * 0.5f, (b.lAn.Y + b.rAn.Y) * 0.5f};
    return b;
}

static PlayerWeapon GetPlayerWeaponGRSO(uintptr_t base) {
    PlayerWeapon p;
    uintptr_t addr[3];
    vm_readv(getA(base + OffsetsAll64::Children), addr, sizeof(addr));
    for (int i = 0; i < (int)(sizeof(addr)/sizeof(uintptr_t)); i++) {
        if (isValid64(addr[0]) && getI(addr[i] + OffsetsAll64::DrawShootLineTime) == 2) {
            p.isWeapon = true;
            p.id   = getI(getA(addr[i] + OffsetsAll64::WeaponEntityComp) + OffsetsAll64::WeaponId);
            p.ammo = getI(addr[i] + OffsetsAll64::CurBulletNumInClip);
        }
    }
    return p;
}

// ── Main reader thread ────────────────────────────────────────────────────────

static void grso_close() {
    if (g_sock >= 0) { close(g_sock); g_sock = -1; }
}

static void* grsoThreadFunc(void*) {
    pid = getpid();
    grso_log("liblust thread START  pid=%d", pid);

    int gameType = 3; // default BGMI
    FILE* tf = fopen("/data/data/com.zero.esterfucks/files/gametype.bin", "rb");
    if (!tf) tf = fopen("/data/user/0/com.zero.esterfucks/files/gametype.bin", "rb");
    if (tf) {
        int b = fgetc(tf);
        if (b >= 1 && b <= 3) gameType = b;
        fclose(tf);
    }
    grso_log("gameType=%d", gameType);

    OffsetsAll64::GameType64(gameType);
    OffsetsGame::GameOffset(gameType);
    OffsetsAllBt64::GameType64(gameType);
    using namespace OffsetsAllBt64;

    for (;;) {
        for (int r = 0; !grso_connect(); r++) {
            if (r % 30 == 0) grso_log("connect to \\0XARG failed (attempt %d), retrying", r + 1);
            sleep(1);
        }
        grso_log("connected to \\0XARG server");

        uintptr_t base = 0;
        for (int w = 0; (base = getBase()) == 0; w++) {
            if (w % 10 == 0) grso_log("waiting for libUE4.so in maps... %ds", w);
            sleep(1);
        }
        grso_log("base=0x%lx  GNames=0x%lx  GWorld=0x%lx",
                 (unsigned long)base,
                 (unsigned long)OffsetsGame::GNames,
                 (unsigned long)OffsetsGame::GWorld);

        Request request{};
        if (!grso_recv(&request, sizeof(request))) {
            grso_log("init Request not received, reconnecting");
            grso_close();
            continue;
        }
        grso_log("init Request received Mode=%d  screen=%dx%d",
                 request.Mode, request.ScreenWidth, request.ScreenHeight);
        width  = request.ScreenWidth  ? request.ScreenWidth  : 1080;
        height = request.ScreenHeight ? request.ScreenHeight : 2400;

        Response emptyResp{};
        grso_send(&emptyResp, sizeof(emptyResp));

        grso_log("entering main loop...");
        int loopCount = 0;

    // Main loop: receive Request → build Response → send back
    while (grso_recv(&request, sizeof(request))) {
        loopCount++;

        width  = request.ScreenWidth  ? request.ScreenWidth  : width;
        height = request.ScreenHeight ? request.ScreenHeight : height;

        if (loopCount % 100 == 0)
            grso_log("loop#%d  base=0x%lx  pid=%d", loopCount, (unsigned long)base, pid);

        // Check base periodically
        if (loopCount % 1000 == 0 && base == 0) {
            base = getBase();
            if (base == 0) {
                grso_log("base still 0 — game unloaded?");
                Response emptyR{}; grso_send(&emptyR, sizeof(emptyR));
                continue;
            }
        }

        Response resp{};
        memset(&resp, 0, sizeof(resp));

        auto uWorld        = getA(getA(base + OffsetsGame::GWorld) - 0x20);
        if (!isValid64(uWorld)) { grso_send(&resp, sizeof(resp)); continue; }

        auto level         = getA(uWorld + OffsetsAll64::PersistentLevel);
        auto netDriver     = getA(uWorld + OffsetsAll64::NetDriver);
        auto serverCon     = getA(netDriver + OffsetsAll64::ServerConnection);
        auto playerController = getA(serverCon + OffsetsAll64::PlayerController);
        auto uMyObject     = getA(playerController + OffsetsAll64::STExtraBaseCharacter);
        auto gname         = getA(getA(base + OffsetsGame::GNames) + 0x110);
        auto CameraManager = getA(playerController + OffsetsAll64::PlayerCameraManager);
        auto LocalPlayer   = getA(playerController + OffsetsAll64::AcknowledgedPawn);

        FMinimalViewInfo POV;
        FCameraCacheEntry CameraCache;
        CameraView cameraView;
        if (CameraManager) {
            CameraCache = Read<FCameraCacheEntry>(CameraManager + OffsetsAll64::CameraCache);
            POV = CameraCache.POV;
            cameraView = getCameraView(CameraManager + OffsetsAll64::CameraCache + OffsetsAll64::POV);
        }

        resp.fov    = tanf(POV.FOV * (3.14159265f / 360.0f));
        resp.InLobby = false;

        auto ActorArray = Read<TArray<uint64_t>>(DecryptActorsArray64(level, 0xA0, 0x448));
        char name[100];
        float healthbuff[2];
        int myteamID = 101;
        Vec3 MyPos = cameraView.Location;

        float bestScr = 1e9f;
        Vec3 bestTgt(0.f, 0.f, 0.f);
        bool haveTgt = false;
        // Our own pawn: firing / ADS state gates the aimbot (reference behaviour)
        bool selfFiring = false, selfADS = false;
        if (LocalPlayer && isValid64(LocalPlayer)) {
            selfFiring = Read<uint8_t>(LocalPlayer + OffsetsAll64::bIsWeaponFiring) != 0;
            selfADS    = Read<uint8_t>(LocalPlayer + OffsetsAll64::bIsGunADS) != 0;
        }
        bool aimAllowed = request.otherFeature.Aimbot &&
                          (!request.options.pour || selfFiring);   // pour = "aim only while firing"
        int actorCount = (ActorArray.count > 0 && ActorArray.count < 200000) ? ActorArray.count : 0;
        for (int i = 0; i < actorCount && resp.PlayerCount < maxplayerCount; i++) {
            uintptr_t pBase = ActorArray[i];
            if (!isValid64(pBase)) continue;
            if (getI(pBase + SIZE) != 8) continue;

            getGNameRes(gname, pBase, name);
            if (strlen(name) < 5) continue;

            if (strstr(name, "Lobby") || strstr(name, "Lobby_") || strstr(name, "_Lobby"))
                resp.InLobby = true;

            if (strstr(name, "BP_PlayerPawn") || strstr(name, "BP_PlayerCharacter") ||
                strstr(name, "CharacterModelTaget") || strstr(name, "BP_PlayerCharacter_Mecha")) {

                if (getI(pBase + OffsetsAll64::bDead)) continue;

                vm_readv(pBase + OffsetsAll64::Health, healthbuff, sizeof(healthbuff));
                PlayerData* data = &resp.Players[resp.PlayerCount];
                memset(data, 0, sizeof(*data));
                data->Health = (healthbuff[1] > 0.f) ? (healthbuff[0] / healthbuff[1] * 100.f) : 0.f;
                data->TeamID = getI(pBase + OffsetsAll64::TeamID);
                int me = getI(pBase + OffsetsAll64::Role);

                if (me == 258) {
                    myteamID = data->TeamID;
                    // Apply memory hacks on self (same process — direct writes work)
                    if (request.otherFeature.LessRecoil) {
                        float nv = 3.0f;
                        vm_writev(base + OffsetsAll64::CustomTimeDilation, &nv, sizeof(nv));
                    }
                    if (request.otherFeature.WideView > 0) {
                        uintptr_t cam = getA(pBase + OffsetsAll64::ThirdPersonCameraComponent);
                        if (cam) {
                            static const float fovValues[] = {85,90,95,100,110,120,130,140};
                            int idx = request.otherFeature.WideView - 1;
                            if (idx >= 0 && idx < 8) {
                                float fov = fovValues[idx];
                                if (getF(cam + OffsetsAll64::FieldOfView) != fov)
                                    vm_writev(cam + OffsetsAll64::FieldOfView, &fov, sizeof(fov));
                            }
                        }
                    }
                    if (request.otherFeature.SmallCrosshair) {
                        uintptr_t wmc = getA(pBase + OffsetsAll64::WeaponManagerComponent);
                        uintptr_t wep = getA(getA(wmc + OffsetsAll64::CurrentWeaponReplicated) + OffsetsAll64::ShootWeaponEntityComp);
                        if (wep) {
                            float zf = 0.f;
                            if (getF(wep + OffsetsAll64::GameDeviationFactor) != 0.f)
                                vm_writev(wep + OffsetsAll64::GameDeviationFactor, &zf, sizeof(zf));
                        }
                    }
                    continue;
                } else if (me != 257) continue;

                if (data->TeamID == myteamID && myteamID <= 100) continue;

                bool isTrain = strstr(name, "CharacterModelTaget") != nullptr;
                bool isMetro = strstr(name, "PlayerPawn_TPlanAI") != nullptr;

                intptr_t Mesh       = getA(pBase + OffsetsAll64::Mesh);
                uintptr_t LocalMesh = LocalPlayer ? getA(LocalPlayer + OffsetsAll64::Mesh) : 0;
                float EntityRender  = getF(Mesh + OffsetsAll64::LastRenderTime);

                Vec3 ObjPos = GetBoneFromIdxGRSO(pBase, 6);
                // Off-screen players are kept: the overlay counts them and draws arrows for them.

                float LocalRender = LocalMesh ? getF(LocalMesh + OffsetsAll64::LastRenderTime) : -1.0f;
                data->isVisible   = (EntityRender == LocalRender);
                vm_readv(pBase + OffsetsAll64::NearDeathBreath, &data->Healthy, sizeof(data->Healthy));
                // Bot = engine AI flag OR a known bot/training actor class.
                // (Training dummies and metro AI do not always set bIsAI.)
                bool aiFlag = false;
                vm_readv(pBase + OffsetsAll64::bIsAI, &aiFlag, sizeof(aiFlag));
                data->isBot = aiFlag || isTrain || isMetro || strstr(name, "AI") ||
                              strstr(name, "Taget") || strstr(name, "Robot");
                if (request.options.ignoreAi && data->isBot) continue;

                decodeNameCodes(getNameByte(getA(pBase + OffsetsAll64::PlayerName)),
                                data->PlayerNameByte, sizeof(data->PlayerNameByte));
                if (!data->isBot && strlen(data->PlayerNameByte) < 4) continue;
                if (data->PlayerNameByte[0] == '\0') strcpy(data->PlayerNameByte, "BOT");

                {
                    float right, up, fwd;
                    viewSpace(cameraView, ObjPos, right, up, fwd);
                    float vlen = sqrtf(right * right + up * up);
                    data->ScreenDepth = fwd;
                    data->ViewDir.X   = vlen > 0.f ? right / vlen : 0.f;
                    data->ViewDir.Y   = vlen > 0.f ? up / vlen    : 1.f;
                }
                data->Distance      = getDistance(MyPos, ObjPos);
                data->isKnocked     = (data->Health <= 0.f && data->Healthy > 0.f);

                // Off-screen players only need count + edge-arrow data (set above).
                // Bones, weapon and radar are heavy memory reads, so they run on-screen only.
                Vec2 headSc = World2ScreenMain(cameraView, ObjPos);
                bool onScreen = data->ScreenDepth > 1.f &&
                    headSc.X >= -50.f && headSc.X <= width + 100 &&
                    headSc.Y >= -50.f && headSc.Y <= height + 50;
                if (onScreen) {
                    data->HeadLocation  = World2Screen(cameraView, ObjPos);
                    data->RadarLocation = World2RadarRound(CameraCache, ObjPos,
                        {(float)(width / 4), (float)(height / 4)}, request.radarSize);
                    data->StatusPlayer  = getI(pBase + OffsetsAll64::CurrentStates);
                    data->Bone          = GetPlayerBoneGRSO(pBase, cameraView, isTrain, isMetro);
                    data->Weapon        = GetPlayerWeaponGRSO(pBase);
                }
                // Aim candidate: inside the FOV circle, within max distance, closest to centre
                if (aimAllowed && !data->isKnocked && !(request.options.ignoreBot && data->isBot)) {
                    Vec3 tgt = aimTargetPos(pBase, request.options.aimT, isTrain, isMetro);
                    float md = getDistance(MyPos, tgt);
                    if (selfADS) tgt.Z -= (md / 100.0f) * 1.3f;   // drop compensation when scoped (reference)
                    float r, u, f;
                    viewSpace(cameraView, tgt, r, u, f);
                    if (f > 1.f) {
                        Vec2 s = World2ScreenMain(cameraView, tgt);
                        float ddx = s.X - width * 0.5f, ddy = s.Y - height * 0.5f;
                        float scr = sqrtf(ddx * ddx + ddy * ddy);
                        if (scr <= (float)request.options.aimingRange &&
                            md <= (float)request.options.aimingDist && scr < bestScr) {
                            bestScr = scr; bestTgt = tgt; haveTgt = true;
                        }
                    }
                }
                resp.PlayerCount++;
            }
        }

        if (haveTgt && aimAllowed && isValid64(playerController)) {
            float cP, cY, wP, wY;
            bool ok = applyAimRotation(playerController, cameraView.Location, bestTgt,
                                       (float)request.options.aimingSpeed, request.options.Smoothing,
                                       cP, cY, wP, wY);
            static int aimLogTick = 0;
            if ((aimLogTick++ % 90) == 0)
                grso_log("AIM ok=%d cr=(%.2f,%.2f) pov=(%.2f,%.2f) want=(%.2f,%.2f) firing=%d ads=%d",
                         (int)ok, cP, cY, cameraView.Rotation.Pitch, cameraView.Rotation.Yaw, wP, wY,
                         (int)selfFiring, (int)selfADS);
        }

        resp.Success = resp.PlayerCount > 0;
        if (!grso_send(&resp, sizeof(resp))) {
            grso_log("send failed — socket closed");
            break;
        }
    }

        grso_log("main loop exited  loopCount=%d, reconnecting", loopCount);
        grso_close();
        sleep(1);
    }
    return nullptr;
}

// ── Library constructor — fires when the .so is dlopen'd ─────────────────────

__attribute__((constructor))
static void grsoOnLoad() {
    // Start the reader thread detached — host process starts its server thread
    // concurrently, so we may need to retry the connect.
    pthread_t t;
    pthread_attr_t attr;
    pthread_attr_init(&attr);
    pthread_attr_setdetachstate(&attr, PTHREAD_CREATE_DETACHED);
    pthread_create(&t, &attr, grsoThreadFunc, nullptr);
    pthread_attr_destroy(&attr);
}

// JNI_OnLoad required so the JVM can verify the library is valid
JNIEXPORT jint JNI_OnLoad(JavaVM*, void*) {
    return JNI_VERSION_1_6;
}
