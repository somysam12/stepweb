/**
 * liblust.cpp — in-game memory reader, built as liblust.so
 *
 * This library is loaded INTO the game process (com.zero.esterfucks:p1 = BGMI)
 * via AppLifecycleCallback.beforeApplicationOnCreate.  Running inside the game
 * process means ALL memory reads are self-reads — process_vm_readv(getpid(), ...)
 * always succeeds with no ptrace / Yama restriction.
 *
 * Socket role: CLIENT — connects to the \0ESTER server in libesterr.so (host process).
 * Protocol: receive length-prefixed Request, build Response from game memory, send it.
 */

#include <cctype>
#include "INCLUDE/struct.h"      // Response, PlayerData, PlayerBone, Request, etc.
#include "INCLUDE/CameraView.h"
#include "INCLUDE/Offsets2.h"
#include "INCLUDE/Offsets.h"

#include <pthread.h>
#include <atomic>
#include <cmath>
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

// File logger (same ZeroFail.txt as Java side)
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

// Socket client (connects to libesterr.so server on \0ESTER)
#define GRSO_SOCKET_NAME "ESTER"   // abstract socket, prepend \0
static int g_sock = -1;

static bool grso_connect() {
    g_sock = socket(AF_UNIX, SOCK_STREAM, 0);
    if (g_sock < 0) return false;
    struct sockaddr_un addr;
    memset(&addr, 0, sizeof(addr));
    addr.sun_family = AF_UNIX;
    addr.sun_path[0] = '\0';
    memcpy(addr.sun_path + 1, GRSO_SOCKET_NAME, 5); // "ESTER"
    // addrlen = sizeof(sa_family_t) + 1 (\0) + 5 (ESTER) = 2 + 1 + 5 = 8
    if (connect(g_sock, (struct sockaddr*)&addr, 8) == 0)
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

// Game memory helpers (self-contained; not shared with libesterr.so)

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

// Vehicle / grenade ESP helpers.
// Class-name matching and the RelativeLocation offset are not verified on the device yet.
static const uintptr_t kRelLocOff   = 0x1E4;   // USceneComponent::RelativeLocation (reference SDK)
static const float     kBlastRadiusCm = 500.f;  // placeholder impact radius: 5 m

static bool containsCI(const char* hay, const char* needle) {
    size_t nl = strlen(needle);
    for (const char* p = hay; *p; p++) {
        size_t i = 0;
        while (i < nl && p[i] && tolower((unsigned char)p[i]) == tolower((unsigned char)needle[i])) i++;
        if (i == nl) return true;
    }
    return false;
}

// Shape value -> label. Labels follow Zyrox GetVehicleName(); other SDK shapes use their SDK name.
// 0 (Unknown) and MAX have no label.
static const char* kShapeLabel[112] = {
    /*   0 */ "Vehicle",
    /*   1 */ "Motorbike",
    /*   2 */ "Motorbike",
    /*   3 */ "Dacia",
    /*   4 */ "Mini Bus",
    /*   5 */ "Pick Up",
    /*   6 */ "Pick Up",
    /*   7 */ "Buggy",
    /*   8 */ "UAZ",
    /*   9 */ "UAZ",
    /*  10 */ "UAZ",
    /*  11 */ "PG117",
    /*  12 */ "Aquarail",
    /*  13 */ "UAZ",
    /*  14 */ "Mirado",
    /*  15 */ "Mirado",
    /*  16 */ "Rony",
    /*  17 */ "Scooter",
    /*  18 */ "Snow Mobile",
    /*  19 */ "Tuk Tuk",
    /*  20 */ "Snow Bike",
    /*  21 */ "Surf Board",
    /*  22 */ "Snow Board",
    /*  23 */ "UH60",
    /*  24 */ "Amphibious",
    /*  25 */ "Lada Niva",
    /*  26 */ "UAV",
    /*  27 */ "Loot Truck",
    /*  28 */ "ATG Motor Cycle",
    /*  29 */ "Model Y",
    /*  30 */ "ATV",
    /*  31 */ "SciFi",
    /*  32 */ "Lion Dance",
    /*  33 */ "UAZ_PS",
    /*  34 */ "Mega Drop",
    /*  35 */ "Lamborghini",
    /*  36 */ "Lamborghini",
    /*  37 */ "Gold Mirado",
    /*  38 */ "Big Foot",
    /*  39 */ "Dacia",
    /*  40 */ "Pick Up",
    /*  41 */ "Buggy",
    /*  42 */ "UAZ",
    /*  43 */ "Heavy UH60",
    /*  44 */ "Track Vehicle",
    /*  45 */ "Motor glider",
    /*  46 */ "Coupe RB",
    /*  47 */ "Catapult Machine",
    /*  48 */ "Medium Tank",
    /*  49 */ "Wing Man",
    /*  50 */ "Bike",
    /*  51 */ "UTV",
    /*  52 */ "Bike with Rack",
    /*  53 */ "Light Tank",
    /*  54 */ "Heavy Tank",
    /*  55 */ "Raptor Dinosaur",
    /*  56 */ "Pterosaur",
    /*  57 */ "Tyrannosaurus Rex",
    /*  58 */ "Rubber Duck",
    /*  59 */ "Capsule Vehicle",
    /*  60 */ "Reindeer Bio",
    /*  61 */ "Reindeer Cart",
    /*  62 */ "Blanket Vehicle",
    /*  63 */ "Hovering Mecha",
    /*  64 */ "Mecha Vehicle",
    /*  65 */ "Forbidden Vehicle",
    /*  66 */ "Fighter",
    /*  67 */ "Heavy Mecha",
    /*  68 */ "Ocean Vehicle",
    /*  69 */ "Horse",
    /*  70 */ "Amphibious Boat",
    /*  71 */ "War Horse",
    /*  72 */ "Horse Liquid",
    /*  73 */ "Tiger Vehicle",
    /*  74 */ "Mammoth Vehicle",
    /*  75 */ "Store Bus",
    /*  76 */ "Panda",
    /*  77 */ "Panda Ball",
    /*  78 */ "UAV Deer",
    /*  79 */ "Camel",
    /*  80 */ "Titan",
    /*  81 */ "Aircraft",
    /*  82 */ "Pico Bus",
    /*  83 */ "Blanc",
    /*  84 */ "Optimus",
    /*  85 */ "Optimus Vehicle",
    /*  86 */ "Megatron",
    /*  87 */ "Megatron Vehicle",
    /*  88 */ "Skate",
    /*  89 */ "Broom",
    /*  90 */ "Penguin Cart",
    /*  91 */ "Scorpion",
    /*  92 */ "Deer",
    /*  93 */ "UAV Vine",
    /*  94 */ "Police Car",
    /*  95 */ "UAV God View",
    /*  96 */ "MTLB",
    /*  97 */ "Quadcopter Drone",
    /*  98 */ "Custom Vehicle1",
    /*  99 */ "Custom Vehicle2",
    /* 100 */ "Custom Vehicle3",
    /* 101 */ "Custom Vehicle4",
    /* 102 */ "Custom Vehicle5",
    /* 103 */ "Custom Vehicle6",
    /* 104 */ "Custom Vehicle7",
    /* 105 */ "Custom Vehicle8",
    /* 106 */ "Custom Vehicle9",
    /* 107 */ "Custom Vehicle10",
    /* 108 */ "Prepared Veh1",
    /* 109 */ "Prepared Veh2",
    /* 110 */ nullptr,
    /* 111 */ nullptr,
};

// ASTExtraVehicleBase::VehicleShapeType (SDK offset), read only for actors whose class derives from STExtraVehicleBase
static const uintptr_t kVehShapeOff = 0x70D;

// Class check with a small cache keyed by class pointer. Walks UClass->SuperStruct (UStruct +0x30).
static bool isShapeVehicleClass(uintptr_t gname, uintptr_t actor) {
    static uintptr_t cacheCls[256];
    static bool      cacheVal[256];
    static int       cacheN = 0;
    uintptr_t cls = getA(actor + 0x10);   // UObject::ClassPrivate
    if (!isValid64(cls)) return false;
    for (int k = 0; k < cacheN; k++) if (cacheCls[k] == cls) return cacheVal[k];
    bool isVeh = false;
    uintptr_t st = cls;
    for (int depth = 0; depth < 24 && isValid64(st); depth++) {
        char nm[128] = {};
        getGNameRes(gname, st, nm);       // UStruct NamePrivate at +0x18
        if (strcmp(nm, "STExtraVehicleBase") == 0) { isVeh = true; break; }
        st = getA(st + 0x30);             // UStruct::SuperStruct
    }
    if (cacheN < 256) { cacheCls[cacheN] = cls; cacheVal[cacheN] = isVeh; cacheN++; }
    return isVeh;
}

static const char* vehicleLabel(const char* n) {
    if (containsCI(n, "Controller") || containsCI(n, "AIC") || containsCI(n, "Wrapper") || containsCI(n, "Item"))
        return nullptr;
    // Name rules only for vehicle-type names (VH_) and pick-up vehicles (PickUp_ without BP, as in the reference).
    // Case-insensitive keys like "pickup" used to match loot actors, which showed false vehicle labels on the ground.
    bool vhName = strstr(n, "VH_") != nullptr;
    bool pickUp = strstr(n, "PickUp_") != nullptr && strstr(n, "BP") == nullptr;
    if (!vhName && !pickUp) return nullptr;
    // Keys are matched case-insensitively. Order matters: specific keys first.
    static const struct { const char* key; const char* label; } kVeh[] = {
        {"snowmobile", "Snow Mobile"}, {"snowbike", "Snow Bike"}, {"snowboard", "Snow Board"},
        {"surfboard", "Surf Board"}, {"motorbike", "Motorbike"}, {"motorcycle", "Motorbike"},
        {"sidecart", "Motorbike"}, {"dacia", "Dacia"}, {"minibus", "Mini Bus"}, {"pickup", "Pick Up"},
        {"buggy", "Buggy"}, {"uaz", "UAZ"}, {"pg117", "PG117"}, {"aquarail", "Aquarail"},
        {"mirado", "Mirado"}, {"rony", "Rony"}, {"scooter", "Scooter"}, {"tuktuk", "Tuk Tuk"},
        {"tuk", "Tuk Tuk"}, {"uh60", "UH60"}, {"helic", "Helicopter"}, {"amphib", "Amphibious"},
        {"niva", "Lada Niva"}, {"lada", "Lada Niva"},
    };
    for (const auto& v : kVeh) if (containsCI(n, v.key)) return v.label;
    return nullptr;
}

static bool isGrenadeName(const char* n) {
    if (!(strstr(n, "Grenade") || strstr(n, "Frag") || strstr(n, "Molotov"))) return false;
    // A thrown grenade is a projectile actor (BP_Projectile_FragGrenade_C); static grenade-named actors are not live grenades
    if (!strstr(n, "Projectile")) return false;
    // Blast, fire, smoke and effect actors can stay in the world for seconds after the throw
    static const char* kBad[] = {"Predict", "Mark", "Pickup", "Loot", "Item", "Icon", "Drop", "UI",
                                 "Widget", "Box", "Spawn", "Shop", "Explo", "Effect", "Fx", "FX",
                                 "Trail", "Decal", "Smoke", "Fire", "Flame", "Burn", "Light",
                                 "Sound", "Cloud", "Puddle", "Area"};
    for (const char* bad : kBad) if (strstr(n, bad)) return false;
    return true;
}

// Names logged in the debug output (helps to find the real class names on device)
static bool isInterestingName(const char* n) {
    static const char* kTok[] = {"Gren", "Frag", "Molo", "Veh", "Car", "Bike", "Cart", "Board",
                                 "Mobile", "Boat", "Truck", "Scoot", "Buggy", "Dacia"};
    for (const char* t : kTok) if (containsCI(n, t)) return true;
    return false;
}

static const float kLabelLiftCm = 0.f;   // label sits on the vehicle position (as Zyrox K2_GetActorLocation)
static const float kMaxVehicleM  = 400.f;   // ignore vehicles farther than this
static const float kMaxGrenadeM  = 400.f;   // ignore grenade-like actors farther than this (ESP range)

template <typename T>
static bool sameLocation(const T* arr, int n, Vec3 p) {
    for (int i = 0; i < n; i++)
        if (arr[i].Location.X == p.X && arr[i].Location.Y == p.Y && arr[i].Location.Z == p.Z) return true;
    return false;
}

static bool readActorLocation(uintptr_t actor, Vec3& out) {
    uintptr_t root = getA(actor + OffsetsAll64::RootComponent);
    if (!isValid64(root)) return false;
    out = Read<Vec3>(root + kRelLocOff);
    return fabsf(out.X) < 1e7f && fabsf(out.Y) < 1e7f && fabsf(out.Z) < 1e7f;
}

static void projectToScreen(const CameraView& cv, Vec3 loc, float W, float H, Vec2& sc, int& on) {
    float r, u, f;
    viewSpace(cv, loc, r, u, f);
    sc = World2ScreenMain(cv, loc);
    on = (f > 0.f && sc.X >= 0.f && sc.X <= W && sc.Y >= 0.f && sc.Y <= H) ? 1 : 0;
}

static Vec3 GetBoneFromIdxGRSO(uintptr_t actor, int idx) {
    uintptr_t boneAddr = getA(actor + OffsetsAll64::Mesh);
    struct D3DMatrix baseMatrix = getOMatrix(boneAddr + OffsetsAll64::FixAttachInfoList + 0x10);
    boneAddr = getA(boneAddr + OffsetsAll64::StaticMesh);
    struct D3DMatrix oMatrix = getOMatrix(boneAddr + idx * 48);
    return mat2Cord(oMatrix, baseMatrix);
}

// Aimbot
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
// Step per tick = sign(delta) * min(|delta|, 25 * speed%) / smoothness.
// Never overshoots (smoothness >= 1), so a high speed cannot send the aim to the ground.
static bool applyAimRotation(uintptr_t pc, Vec3 cam, Vec3 tgt, float speedPct, float smooth,
                             float& outCurP, float& outCurY, float& outWantP, float& outWantY) {
    uintptr_t cr = pc + OffsetsAll64::ControlRotation;
    // The engine stores angles normalized to [0,360): wrap to (-180,180] like the reference view angles
    float curP = wrap180(getF(cr));
    float curY = wrap180(getF(cr + 4));
    outCurP = curP; outCurY = curY;
    aimAngles(cam, tgt, outWantP, outWantY);
    if (!(fabsf(curP) < 95.f) || !(fabsf(curY) < 1e4f))
        return false;   // not a sane angle: offset/layout mismatch, never write garbage

    float maxStep = 25.0f * (speedPct / 100.0f);
    float div     = smooth < 1.0f ? 1.0f : smooth;
    float dP = wrap180(outWantP - curP);
    float dY = wrap180(outWantY - curY);
    float nP = clampf(curP + clampf(dP, -maxStep, maxStep) / div, -75.f, 75.f);
    float nY = wrap180(curY + clampf(dY, -maxStep, maxStep) / div);
    vm_writev(cr,     &nP, sizeof(nP));
    vm_writev(cr + 4, &nY, sizeof(nY));
    return true;
}

// Aim helpers. Offsets from the SDK: USceneComponent RelativeLocation 0x1E4 (= Position),
// ComponentVelocity 0x2C0; UShootWeaponEntity BulletFireSpeed 0x570 (cm/s).
static const uintptr_t kComponentVelocityOff = 0x2C0;
static const uintptr_t kBulletFireSpeedOff   = 0x570;

// A bone read that fails returns a point near the world origin. Aiming there is what looks like
// the aim "repelling" away from the body, so such points are never used.
static bool aimTargetSane(Vec3 tgt, uintptr_t pawn) {
    if (!isValid64(pawn)) return false;
    uintptr_t root = getA(pawn + OffsetsAll64::RootComponent);
    if (!isValid64(root)) return false;
    uintptr_t pos = root + OffsetsAll64::Position;
    float rx = getF(pos), ry = getF(pos + 4), rz = getF(pos + 8);
    if (!(tgt.X == tgt.X) || !(tgt.Y == tgt.Y) || !(tgt.Z == tgt.Z)) return false;
    if (fabsf(tgt.X) + fabsf(tgt.Y) + fabsf(tgt.Z) < 1000.f) return false;   // near origin = bad read
    float hx = tgt.X - rx, hy = tgt.Y - ry, hz = tgt.Z - rz;
    if (sqrtf(hx * hx + hy * hy) > 200.f) return false;                    // bone must be on this body
    return fabsf(hz) <= 250.f;
}

// Weapon BulletFireSpeed of the local pawn (cm/s), 0 when unreadable.
static float bulletSpeedOf(uintptr_t self) {
    if (!isValid64(self)) return 0.f;
    uintptr_t wm = getA(self + OffsetsAll64::WeaponManagerComponent);
    if (!isValid64(wm)) return 0.f;
    uintptr_t w = getA(wm + OffsetsAll64::CurrentWeaponReplicated);
    if (!isValid64(w)) return 0.f;
    return getF(w + kBulletFireSpeedOff);
}

// Target root velocity (cm/s). Zero when unreadable or implausible.
static Vec3 targetVelocity(uintptr_t pawn) {
    uintptr_t root = getA(pawn + OffsetsAll64::RootComponent);
    if (!isValid64(root)) return Vec3(0, 0, 0);
    Vec3 v(getF(root + kComponentVelocityOff), getF(root + kComponentVelocityOff + 4),
           getF(root + kComponentVelocityOff + 8));
    float m = sqrtf(v.X * v.X + v.Y * v.Y + v.Z * v.Z);
    if (!(m == m) || m > 2000.f) return Vec3(0, 0, 0);
    return v;
}

// Aim state handed from the socket loop (target selection, ~frame rate) to the aim thread.
struct AimShared {
    std::atomic<bool>      enabled{false}, pour{false}, train{false}, metro{false};
    std::atomic<int>       aimT{0};
    std::atomic<float>     range{300.f}, maxDist{200.f}, speed{100.f}, smooth{4.f};
    std::atomic<uintptr_t> pc{0}, camMgr{0}, self{0}, pawn{0};
};
static AimShared g_aim;

// Runs at ~60 Hz, independent of the socket/reader loop, like the reference's aim thread:
// fresh camera + bone data every tick, so the aim stays smooth.
static void* aimThreadFunc(void*) {
    unsigned long tick = 0;
    for (;;) {
        usleep(16000);
        uintptr_t pawn = g_aim.pawn.load();
        uintptr_t pc   = g_aim.pc.load();
        uintptr_t cm   = g_aim.camMgr.load();
        uintptr_t self = g_aim.self.load();
        if (!g_aim.enabled.load() || !pawn || !pc || !cm || !isValid64(pawn)) continue;

        bool firing = false, ads = false;
        if (self && isValid64(self)) {
            firing = Read<uint8_t>(self + OffsetsAll64::bIsWeaponFiring) != 0;
            ads    = Read<uint8_t>(self + OffsetsAll64::bIsGunADS) != 0;
        }
        if (g_aim.pour.load() && !firing) continue;   // "only while firing"

        CameraView cv = getCameraView(cm + OffsetsAll64::CameraCache + OffsetsAll64::POV);
        Vec3 tgt = aimTargetPos(pawn, g_aim.aimT.load(), g_aim.train.load(), g_aim.metro.load());
        if (!aimTargetSane(tgt, pawn)) continue;             // bad bone read: hold the aim
        float md = getDistance(cv.Location, tgt);            // meters
        if (md > g_aim.maxDist.load()) continue;
        // Lead a moving target: it keeps moving while the bullet flies (reference: velocity * time of flight)
        float bulletSpeed = bulletSpeedOf(self);
        Vec3 tv = targetVelocity(pawn);
        float velMag = sqrtf(tv.X * tv.X + tv.Y * tv.Y + tv.Z * tv.Z);
        if (bulletSpeed > 5000.f && bulletSpeed < 300000.f) {
            float tof = (md * 100.f) / bulletSpeed;          // seconds
            tgt.X += tv.X * tof; tgt.Y += tv.Y * tof; tgt.Z += tv.Z * tof;
        }
        if (ads) tgt.Z -= md * 1.3f;                         // drop compensation when scoped (reference)

        float r, u, f;
        viewSpace(cv, tgt, r, u, f);
        if (f <= 1.f) continue;
        Vec2 sc = World2ScreenMain(cv, tgt);
        float ddx = sc.X - width * 0.5f, ddy = sc.Y - height * 0.5f;
        if (sqrtf(ddx * ddx + ddy * ddy) > g_aim.range.load()) continue;   // left the FOV circle

        float cP, cY, wP, wY;
        bool ok = applyAimRotation(pc, cv.Location, tgt, g_aim.speed.load(), g_aim.smooth.load(),
                                   cP, cY, wP, wY);
        float errY = wrap180(wY - cY), errP = wP - cP;
        if ((tick % 60) == 0 && (fabsf(errY) > 8.f || fabsf(errP) > 8.f))
            grso_log("AIM err dYaw=%.1f dPitch=%.1f md=%.0f bulletSpeed=%.0f velMag=%.0f",
                     errY, errP, md, bulletSpeed, velMag);
        if ((tick++ % 300) == 0)
            grso_log("AIM ok=%d cr=(%.2f,%.2f) pov=(%.2f,%.2f) want=(%.2f,%.2f) firing=%d ads=%d md=%.1f",
                     (int)ok, cP, cY, cv.Rotation.Pitch, cv.Rotation.Yaw, wP, wY,
                     (int)firing, (int)ads, md);
    }
    return nullptr;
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

// Per-player visibility debounce: a change of state is applied only after it has held for kDebounceMs.
// Keyed by pawn pointer; a slot is reused when another pawn hashes to it.
struct VisDebounce { uintptr_t key; bool stable; bool pending; int64_t since; };
static VisDebounce g_visDeb[128];
static const int64_t kDebounceMs = 150;

static int64_t monoMs() {
    struct timespec ts;
    clock_gettime(CLOCK_MONOTONIC, &ts);
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

static bool debounceVisible(uintptr_t key, bool raw) {
    int64_t now = monoMs();
    VisDebounce& d = g_visDeb[(key >> 4) % 128];
    if (d.key != key) { d.key = key; d.stable = raw; d.pending = raw; d.since = now; return raw; }
    if (raw != d.pending) { d.pending = raw; d.since = now; }
    else if (raw != d.stable && now - d.since >= kDebounceMs) d.stable = raw;
    return d.stable;
}

static PlayerWeapon GetPlayerWeaponGRSO(uintptr_t base) {
    PlayerWeapon p;
    // Current weapon from the weapon manager (same chain as the reference):
    // WeaponManagerComponent -> CurrentWeaponReplicated -> ShootWeaponEntityComp -> WeaponId
    uintptr_t wmc = getA(base + OffsetsAll64::WeaponManagerComponent);
    if (isValid64(wmc)) {
        uintptr_t cur = getA(wmc + OffsetsAll64::CurrentWeaponReplicated);
        if (isValid64(cur)) {
            uintptr_t comp = getA(cur + OffsetsAll64::ShootWeaponEntityComp);
            if (isValid64(comp)) {
                int wid = getI(comp + OffsetsAll64::WeaponId);
                if (wid >= 100000 && wid < 200000) {       // item IDs are 1xxxxx; anything else is a bad read
                    p.isWeapon = true;
                    p.id   = wid;
                    p.ammo = getI(cur + OffsetsAll64::CurBulletNumInClip);
                    return p;
                }
            }
        }
    }
    // Fallback: child actor that is drawn (old path)
    // TArray<child>: data pointer at +0, element count at +8
    uintptr_t arr = getA(base + OffsetsAll64::Children);
    int count = getI(base + OffsetsAll64::Children + 8);
    if (!isValid64(arr) || count <= 0 || count > 64) return p;
    if (count > 8) count = 8;
    uintptr_t addr[8] = {0};
    vm_readv(arr, addr, (size_t)count * sizeof(uintptr_t));
    for (int i = 0; i < count; i++) {
        // Check each element (the old code checked addr[0] on every pass)
        if (!isValid64(addr[i])) continue;
        if (getI(addr[i] + OffsetsAll64::DrawShootLineTime) != 2) continue;
        uintptr_t comp = getA(addr[i] + OffsetsAll64::WeaponEntityComp);
        if (!isValid64(comp)) continue;
        int wid = getI(comp + OffsetsAll64::WeaponId);
        if (wid < 100000 || wid >= 200000) continue;
        p.isWeapon = true;
        p.id   = wid;
        p.ammo = getI(addr[i] + OffsetsAll64::CurBulletNumInClip);
        break;
    }
    return p;
}

// ---- Line of sight (occlusion) through the engine's Controller.LineOfSightTo ----
// Zyrox calls it via UObject::ProcessEvent (vtable slot 76) with the UFunction found by name.
// Enabled only when the probe below validates the array, the function and the ProcessEvent slot.
static uintptr_t g_losFn = 0;          // UFunction* Engine.Controller.LineOfSightTo
static bool      g_losReady = false;
static const int kProcessEventIdx = 76;
static const uintptr_t kUFnFlagsOff = 0x88;      // UFunction::FunctionFlags (first UFunction field)
static const uintptr_t kUFnParmsSizeOff = 0x8E;  // UFunction::ParmsSize (int16), after NumParms (int8) at 0x8C

// True when the camera (controller view point) has a clear line to the actor, with alternate checks
// (several points on the body), i.e. the player is not behind cover. ViewPoint zero = controller eyes.
static bool losVisible(uintptr_t controller, uintptr_t actor) {
    if (!g_losReady || !isValid64(controller) || !isValid64(actor)) return false;
    uintptr_t pe = getA(getA(controller) + kProcessEventIdx * 8);
    if (!isValid64(pe)) return false;
    // AController_LineOfSightTo_Params: Other@0, ViewPoint@8 (12 bytes), bAlternateChecks@20, ReturnValue@21
    uint8_t parms[64] = {0};
    memcpy(parms, &actor, sizeof(actor));
    parms[20] = 1;
    uint32_t oldFlags = (uint32_t)getI(g_losFn + kUFnFlagsOff);
    bool patched = !(oldFlags & 0x400);           // native flag, as Zyrox sets it for the call
    if (patched) { uint32_t nf = oldFlags | 0x400; vm_writev(g_losFn + kUFnFlagsOff, &nf, sizeof(nf)); }
    ((void (*)(uintptr_t, uintptr_t, void*))pe)(controller, g_losFn, parms);
    if (patched) vm_writev(g_losFn + kUFnFlagsOff, &oldFlags, sizeof(oldFlags));
    return parms[21] != 0;
}

// ---- Read-only probe (no engine calls): validates the GUObjectArray RVA for this build ----
// FUObjectArray: 4 ints, then TUObjectArray { FUObjectItem* Objects; int MaxElements; int NumElements; }.
// FUObjectItem = { UObject* Object; int Flags; int ClusterIndex; int Serial } -> stride 24.
// Sanity: a correct array holds thousands of UClass objects. A wrong RVA gives almost none.
static void probeGUObjectArray(uintptr_t libBase, uintptr_t gname) {
    const uintptr_t kGUObjectRVA = 0xF0C0A70;   // Zyrox BGMI value, to verify on device
    const int kItem = 24;
    uintptr_t guo  = libBase + kGUObjectRVA;
    uintptr_t objs = getA(guo + 0x10);
    int num        = getI(guo + 0x1C);
    grso_log("probe GUObjectArray rva=0x%lx Objects=0x%lx Num=%d", (unsigned long)kGUObjectRVA,
             (unsigned long)objs, num);
    if (!isValid64(objs) || num <= 1000 || num > 2000000) { grso_log("probe FAIL: bad array header"); return; }
    long t0 = (long)time(nullptr);
    static uint8_t blk[1024 * 24];
    int classCount = 0, validObj = 0, fnCount = 0;
    uintptr_t fnObj = 0;
    char cname[128], oname[128];
    for (int b = 0; b < num; b += 1024) {
        int n = (num - b < 1024) ? (num - b) : 1024;
        vm_readv(objs + (uintptr_t)b * kItem, blk, (size_t)n * kItem);
        for (int k = 0; k < n; k++) {
            uintptr_t o = 0;
            memcpy(&o, blk + (size_t)k * kItem, sizeof(o));
            if (!isValid64(o)) continue;
            validObj++;
            uintptr_t cls = getA(o + 0x10);
            if (!isValid64(cls)) continue;
            cname[0] = 0;
            getGNameRes(gname, cls, cname);
            if (strcmp(cname, "Class") == 0) classCount++;
            else if (strcmp(cname, "Function") == 0) {
                oname[0] = 0;
                getGNameRes(gname, o, oname);
                if (strcmp(oname, "LineOfSightTo") == 0) { fnCount++; fnObj = o; }
            }
        }
    }
    grso_log("probe done in %lds: validObj=%d UClass=%d LineOfSightTo=%d obj=0x%lx",
             (long)time(nullptr) - t0, validObj, classCount, fnCount, (unsigned long)fnObj);
    // Verify the ProcessEvent slot (vtable index 76) and the UFunction header before LOS is enabled
    uintptr_t pe = 0; uint32_t flags = 0, parms = 0;
    if (fnCount == 1 && isValid64(fnObj)) {
        pe    = getA(getA(fnObj) + kProcessEventIdx * 8);
        flags = (uint32_t)getI(fnObj + kUFnFlagsOff);
        parms = (uint32_t)(getI(fnObj + kUFnParmsSizeOff) & 0xFFFF);
    }
    bool peOk = pe > libBase && pe < libBase + 0x10000000;
    grso_log("probe PE slot=0x%lx inLib=%d UFunction flags=0x%x parmsSize=%u", (unsigned long)pe, (int)peOk,
             flags, parms);
    // Our params struct is 22 bytes (Other 8 + ViewPoint 12 + bAlternateChecks 1 + ReturnValue 1)
    bool ready = classCount > 1000 && fnCount == 1 && peOk && parms >= 22 && parms <= 64;
    if (ready) { g_losFn = fnObj; g_losReady = true; }
    grso_log("probe RESULT: %s", ready ? "OK (LOS enabled for aim)" : "NOT VALID (LOS disabled, aim idle)");
}

// Aim target kept between frames (sticky lock); 0 = none
static uintptr_t g_lockedPawn = 0;

// Colour line of sight per on-screen player. Cached 400 ms, a change needs two equal samples,
// and at most 4 engine calls per reader frame. Unknown counts as out of cover.
struct LosCache { uintptr_t key; int state; int pend; int64_t t; };   // state: 1 clear, 0 blocked, -1 unknown
static LosCache g_los[64];
static int g_losCallsThisFrame = 0;
static LosCache* losFind(uintptr_t key) {
    for (auto& c : g_los) if (c.key == key) return &c;
    return nullptr;
}
static LosCache* losAlloc(uintptr_t key) {
    LosCache* e = &g_los[0];
    for (auto& c : g_los) if (c.t < e->t) e = &c;     // reuse the oldest slot
    e->key = key; e->state = -1; e->pend = 0; e->t = 0;
    return e;
}
// Time of the last sample for this player (0 = never): the stalest players are refreshed first
static int64_t losLastSample(uintptr_t key) {
    LosCache* e = losFind(key);
    return e ? e->t : 0;
}
// Refresh one player if its sample is older than 400 ms and the frame budget allows
static void losRefresh(uintptr_t pc, uintptr_t key, float distM) {
    if (!g_losReady || distM > 250.f || g_losCallsThisFrame >= 4) return;
    LosCache* e = losFind(key);
    if (!e) e = losAlloc(key);
    int64_t now = monoMs();
    if (now - e->t < 400) return;
    g_losCallsThisFrame++;
    int raw = losVisible(pc, key) ? 1 : 0;
    e->t = now;
    if (e->state == -1 || raw == e->state) { e->state = raw; e->pend = 0; }
    else if (++e->pend >= 2) { e->state = raw; e->pend = 0; }
}
// True = out of cover. Unknown (no sample yet, or probe not valid) counts as out of cover.
static bool losOutOfCover(uintptr_t key) {
    if (!g_losReady) return true;
    LosCache* e = losFind(key);
    return !e || e->state != 0;
}

// Main reader thread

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
        // Wait for the engine first: only the game process has libUE4.so. Other processes that
        // load this library never connect, so they never take the server's single client slot.
        uintptr_t base = 0;
        for (int w = 0; (base = getBase()) == 0; w++) {
            if (w % 600 == 0) grso_log("waiting for libUE4.so in maps... %ds", w);
            sleep(1);
        }
        for (int r = 0; !grso_connect(); r++) {
            if (r % 30 == 0) grso_log("connect to \\0ESTER failed (attempt %d), retrying", r + 1);
            sleep(1);
        }
        grso_log("connected to \\0ESTER server");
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
        static bool guProbed = false;
        if (!guProbed && loopCount >= 50) { guProbed = true; probeGUObjectArray(base, gname); }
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
        g_losCallsThisFrame = 0;
        int onScrIdx[16];
        uintptr_t onScrBase[16];
        int onScrCount = 0;
        uintptr_t bestPawn = 0;
        char bestName[100] = "";
        bool bestTrain = false, bestMetro = false;
        // Our own pawn: firing / ADS state gates the aimbot (reference behaviour)
        bool selfFiring = false, selfADS = false;
        if (LocalPlayer && isValid64(LocalPlayer)) {
            selfFiring = Read<uint8_t>(LocalPlayer + OffsetsAll64::bIsWeaponFiring) != 0;
            selfADS    = Read<uint8_t>(LocalPlayer + OffsetsAll64::bIsGunADS) != 0;
        }
        bool aimAllowed = request.otherFeature.Aimbot &&
                          (!request.options.pour || selfFiring);   // pour = "aim only while firing"
        int actorCount = (ActorArray.count > 0 && ActorArray.count < 200000) ? ActorArray.count : 0;
        int dbgBudget = (loopCount % 300 == 0) ? 24 : 0;
        for (int i = 0; i < actorCount && resp.PlayerCount < maxplayerCount; i++) {
            uintptr_t pBase = ActorArray[i];
            if (!isValid64(pBase)) continue;
            if (getI(pBase + SIZE) != 8) continue;

            getGNameRes(gname, pBase, name);
            if (strlen(name) < 5) continue;

            if (request.otherFeature.ShowVehicle || request.otherFeature.ShowGrenade) {
                const char* vlabel = nullptr;
                if (request.otherFeature.ShowVehicle && resp.VehicleCount < maxvehicleCount) {
                    // Exact name from the shape enum when the actor is a vehicle class, name rules otherwise
                    if (isShapeVehicleClass(gname, pBase)) {
                        uint8_t sh = Read<uint8_t>(pBase + kVehShapeOff);
                        if (sh < 112) vlabel = kShapeLabel[sh];
                    }
                    if (!vlabel) vlabel = vehicleLabel(name);
                }
                bool nade = request.otherFeature.ShowGrenade && resp.GrenadeCount < maxgrenadeCount &&
                            isGrenadeName(name);
                bool interesting = dbgBudget > 0 && isInterestingName(name);
                if (vlabel || nade || interesting) {
                    Vec3 loc;
                    if (readActorLocation(pBase, loc) && fabsf(loc.X) + fabsf(loc.Y) + fabsf(loc.Z) > 1.f) {
                        float dist = sqrtf((loc.X - MyPos.X) * (loc.X - MyPos.X) +
                                           (loc.Y - MyPos.Y) * (loc.Y - MyPos.Y) +
                                           (loc.Z - MyPos.Z) * (loc.Z - MyPos.Z)) / 100.f;
                        if (interesting) {
                            grso_log("cand %s veh=%d gren=%d dist=%.0f", name, vlabel != nullptr, nade, dist);
                            dbgBudget--;
                        }
                        if (vlabel && dist <= kMaxVehicleM && !sameLocation(resp.Vehicles, resp.VehicleCount, loc)) {
                            VehicleData& v = resp.Vehicles[resp.VehicleCount++];
                            strncpy(v.VehicleName, vlabel, sizeof(v.VehicleName) - 1);
                            v.Location = loc;
                            v.Distance = dist;
                            Vec3 top = loc;
                            top.Z += kLabelLiftCm;
                            projectToScreen(cameraView, top, (float)width, (float)height, v.Screen, v.OnScreen);
                        }
                        if (nade && dist <= kMaxGrenadeM && !sameLocation(resp.Grenade, resp.GrenadeCount, loc)) {
                            GrenadeData& g = resp.Grenade[resp.GrenadeCount++];
                            g.type = 0;
                            g.Location = loc;
                            g.Distance = dist;
                            projectToScreen(cameraView, loc, (float)width, (float)height, g.Screen, g.OnScreen);
                            for (int k = 0; k < 16; k++) {
                                float ang = k * (6.2831853f / 16.f);
                                Vec3 p(loc.X + kBlastRadiusCm * cosf(ang), loc.Y + kBlastRadiusCm * sinf(ang), loc.Z);
                                projectToScreen(cameraView, p, (float)width, (float)height, g.Ring[k], g.RingOn[k]);
                            }
                            g.ScreenRadius = 0.f;
                        }
                    }
                }
            }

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
                // In view = rendered this frame or the last one. Exact equality flickered by a frame,
                // so a tolerance is used. The on-screen render time is preferred when the local value
                // proves the engine keeps it updated (it is at +4 from LastRenderTime).
                bool rawVisible = LocalMesh && fabsf(EntityRender - LocalRender) < 0.05f;
                data->isVisible = debounceVisible(pBase, rawVisible);
                vm_readv(pBase + OffsetsAll64::NearDeathBreath, &data->Healthy, sizeof(data->Healthy));
                // Bot = engine AI flag OR a known bot/training actor class.
                // (Training dummies and metro AI do not always set bIsAI.)
                bool aiFlag = false;
                vm_readv(pBase + OffsetsAll64::bIsAI, &aiFlag, sizeof(aiFlag));
                // bEnsure is the bot flag Zyrox ESP uses. BGMI's bIsAI (0xA50) read 0 for every player in the log.
                bool ensureFlag = false;
                if (OffsetsAll64::bEnsure) vm_readv(pBase + OffsetsAll64::bEnsure, &ensureFlag, sizeof(ensureFlag));
                data->isBot = ensureFlag || aiFlag || isTrain || isMetro || strstr(name, "AI") ||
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
                if (dbgBudget > 0 && loopCount % 300 == 0) {
                    // los: engine line of sight (1 = clear, 0 = blocked, -1 = not checked / probe not valid)
                    int losDbg = (g_losReady && data->Distance <= 250.f) ? (losVisible(playerController, pBase) ? 1 : 0) : -1;
                    grso_log("pl %s bot=%d ai=%d ens=%d dist=%.0f vis=%d dlr=%.3f los=%d", data->PlayerNameByte,
                             (int)data->isBot, (int)aiFlag, (int)ensureFlag, data->Distance, (int)data->isVisible,
                             EntityRender - LocalRender, losDbg);
                    dbgBudget--;
                }

                // Off-screen players only need count + edge-arrow data (set above).
                // Bones, weapon and radar are heavy memory reads, so they run on-screen only.
                // Head or pelvis in a generous area: a prone head can project below the screen while the body is visible
                Vec2 headSc = World2ScreenMain(cameraView, ObjPos);
                Vec2 pelvisSc = World2ScreenMain(cameraView, GetBoneFromIdxGRSO(pBase, 1));
                auto inView = [&](const Vec2& p) {
                    return p.X >= -width * 0.25f && p.X <= width * 1.25f &&
                           p.Y >= -height * 0.5f && p.Y <= height * 1.5f;
                };
                bool onScreen = data->ScreenDepth > 1.f && (inView(headSc) || inView(pelvisSc));
                if (onScreen) {
                    if (onScrCount < 16) { onScrIdx[onScrCount] = resp.PlayerCount; onScrBase[onScrCount] = pBase; onScrCount++; }
                    data->HeadLocation  = World2Screen(cameraView, ObjPos);
                    data->RadarLocation = World2RadarRound(CameraCache, ObjPos,
                        {(float)(width / 4), (float)(height / 4)}, request.radarSize);
                    data->StatusPlayer  = getI(pBase + OffsetsAll64::CurrentStates);
                    data->Bone          = GetPlayerBoneGRSO(pBase, cameraView, isTrain, isMetro);
                    data->Weapon        = GetPlayerWeaponGRSO(pBase);
                    if (dbgBudget > 0 && loopCount % 300 == 0)
                        grso_log("wpn %s ok=%d id=%d", data->PlayerNameByte, (int)data->Weapon.isWeapon, data->Weapon.id);
                }
                // Aim candidate: inside the FOV, within max distance, closest to the crosshair (no cover check)
                if (aimAllowed && !data->isKnocked && !(request.options.ignoreBot && data->isBot)) {
                    if (!g_losReady) {
                        static bool losWarned = false;
                        if (!losWarned) { losWarned = true; grso_log("aim idle: line-of-sight not validated by the probe"); }
                    }
                    Vec3 tgt = aimTargetPos(pBase, request.options.aimT, isTrain, isMetro);
                    bool saneT = aimTargetSane(tgt, pBase);
                    float md = getDistance(MyPos, tgt);
                    if (selfADS) tgt.Z -= md * 1.3f;   // drop compensation when scoped (reference)
                    float r, u, f;
                    viewSpace(cameraView, tgt, r, u, f);
                    if (f > 1.f) {
                        Vec2 s = World2ScreenMain(cameraView, tgt);
                        float ddx = s.X - width * 0.5f, ddy = s.Y - height * 0.5f;
                        float scr = sqrtf(ddx * ddx + ddy * ddy);
                        if (scr <= (float)request.options.aimingRange &&
                            md <= (float)request.options.aimingDist) {
                            // Sticky lock: keep the current target while it stays valid
                            float score = scr - (pBase == g_lockedPawn ? 1e6f : 0.f);
                            // Only players with a clear line from the camera (out of cover) can be targeted
                            if (saneT && score < bestScr && losVisible(playerController, pBase)) {
                                bestScr = score; bestTgt = tgt; haveTgt = true;
                                bestPawn = pBase; bestTrain = isTrain; bestMetro = isMetro;
                                memcpy(bestName, data->PlayerNameByte, sizeof(bestName));
                            }
                        }
                    }
                }
                resp.PlayerCount++;
            }
        }

        // Colour line of sight for on-screen players: stalest first, so every player gets its turn
        // within the per-frame budget (a fixed order starved the later players).
        {
            int64_t age[16];
            int64_t nowL = monoMs();
            for (int a = 0; a < onScrCount; a++) age[a] = nowL - losLastSample(onScrBase[a]);
            for (int a = 0; a < onScrCount; a++)
                for (int b2 = a + 1; b2 < onScrCount; b2++)
                    if (age[b2] > age[a]) {
                        std::swap(age[a], age[b2]);
                        std::swap(onScrBase[a], onScrBase[b2]);
                        std::swap(onScrIdx[a], onScrIdx[b2]);
                    }
            for (int a = 0; a < onScrCount; a++) {
                PlayerData* pd = &resp.Players[onScrIdx[a]];
                losRefresh(playerController, onScrBase[a], pd->Distance);
                pd->isVisible = losOutOfCover(onScrBase[a]);
            }
        }

        // Aim runs in its own thread; here we only publish the current state and target
        static bool aimThreadStarted = false;
        if (!aimThreadStarted) {
            aimThreadStarted = true;
            pthread_t at;
            if (pthread_create(&at, nullptr, aimThreadFunc, nullptr) == 0) pthread_detach(at);
        }
        g_aim.enabled.store(request.otherFeature.Aimbot);
        g_aim.pour.store(request.options.pour);
        g_aim.aimT.store(request.options.aimT);
        g_aim.range.store((float)request.options.aimingRange);
        g_aim.maxDist.store((float)request.options.aimingDist);
        g_aim.speed.store((float)request.options.aimingSpeed);
        g_aim.smooth.store(request.options.Smoothing);
        g_aim.train.store(bestTrain);
        g_aim.metro.store(bestMetro);
        g_aim.pc.store(playerController);
        g_aim.camMgr.store(CameraManager);
        g_aim.self.store(LocalPlayer);
        static int64_t lockLostAt = 0;
        uintptr_t aimPawn = haveTgt ? bestPawn : 0;
        if (haveTgt) lockLostAt = 0;
        else if (g_lockedPawn) {
            if (!lockLostAt) lockLostAt = monoMs();
            if (monoMs() - lockLostAt <= 250) aimPawn = g_lockedPawn;
            else lockLostAt = 0;
        }
        g_aim.pawn.store(aimPawn);
        if (haveTgt && loopCount % 300 == 0)
            grso_log("AIM tgt=%s los=1 md=%.0f", bestName, getDistance(MyPos, bestTgt));
        g_lockedPawn = aimPawn;

        resp.Success = resp.PlayerCount > 0;
        if (loopCount % 300 == 0 && (resp.VehicleCount || resp.GrenadeCount)) {
            // Debug: which actor classes matched, to verify the name rules on device
            for (int k = 0; k < resp.VehicleCount && k < 3; k++)
                grso_log("veh[%d] %s dist=%.0f onScreen=%d", k, resp.Vehicles[k].VehicleName,
                         resp.Vehicles[k].Distance, resp.Vehicles[k].OnScreen);
            for (int k = 0; k < resp.GrenadeCount && k < 3; k++)
                grso_log("grenade[%d] dist=%.0f onScreen=%d radiusPx=%.0f", k,
                         resp.Grenade[k].Distance, resp.Grenade[k].OnScreen, resp.Grenade[k].ScreenRadius);
        }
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

// Library constructor — fires when the .so is dlopen'd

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
