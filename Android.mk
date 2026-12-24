LOCAL_PATH:= $(call my-dir)

# ── sock64: game-process client ELF (arm64 only) ─────────────────────────────
ifeq ($(TARGET_ARCH),arm64)
include $(CLEAR_VARS)
LOCAL_MODULE    := sock64
LOCAL_SRC_FILES := Main64.cpp
LOCAL_C_INCLUDES+= $(LOCAL_PATH)
LOCAL_CFLAGS    := -Wno-error=format-security -fvisibility=hidden -ffunction-sections -fdata-sections -w
LOCAL_CFLAGS    += -fno-rtti -fno-exceptions -fpermissive
LOCAL_CPPFLAGS  := -Wno-error=format-security -fvisibility=hidden -ffunction-sections -fdata-sections -w -std=c++17
LOCAL_CPPFLAGS  += -Wno-error=c++11-narrowing -fms-extensions -fno-rtti -fno-exceptions -fpermissive
LOCAL_LDFLAGS   += -Wl,--gc-sections,--strip-all -llog
LOCAL_LDFLAGS   += -L$(SYSROOT)/usr/lib -lz -llog
LOCAL_ARM_MODE  := arm
include $(BUILD_EXECUTABLE)
endif

# ── libhack: socket server + JNI bridge for overlay ──────────────────────────
include $(CLEAR_VARS)
LOCAL_MODULE    := hack
LOCAL_CFLAGS    := -Wno-error=format-security -fvisibility=hidden -w -O2
LOCAL_CPPFLAGS  := -std=c++17 -fno-rtti -fno-exceptions -fpermissive $(LOCAL_CFLAGS)
LOCAL_LDFLAGS   := -Wl,--gc-sections,--strip-all
LOCAL_ARM_MODE  := arm
LOCAL_C_INCLUDES:= $(LOCAL_PATH)/ $(LOCAL_PATH)/includes
LOCAL_SRC_FILES := libhack.cpp
LOCAL_LDLIBS    := -llog
LOCAL_C_INCLUDES+= $(LOCAL_PATH)
include $(BUILD_SHARED_LIBRARY)

# ── libgamereader: in-game reader, injected into game process via AppLifecycleCallback
ifeq ($(TARGET_ARCH),arm64)
include $(CLEAR_VARS)
LOCAL_MODULE    := gamereader
LOCAL_CFLAGS    := -Wno-error=format-security -fvisibility=hidden -w -O2
LOCAL_CPPFLAGS  := -std=c++17 -fno-rtti -fno-exceptions -fpermissive $(LOCAL_CFLAGS)
LOCAL_LDFLAGS   := -Wl,--gc-sections,--strip-all
LOCAL_ARM_MODE  := arm
LOCAL_C_INCLUDES:= $(LOCAL_PATH)/ $(LOCAL_PATH)/includes $(LOCAL_PATH)/INCLUDE
LOCAL_SRC_FILES := gamereader_so.cpp
LOCAL_LDLIBS    := -llog
include $(BUILD_SHARED_LIBRARY)
endif

# ── libkc (orig ZeroKill auth): keep as-is ───────────────────────────────────
include $(CLEAR_VARS)

LOCAL_MODULE := ZeroKill

LOCAL_CFLAGS := -Wno-error=format-security -fvisibility=hidden -ffunction-sections -fdata-sections -w
LOCAL_CFLAGS += -fno-rtti -fno-exceptions -fpermissive
LOCAL_CPPFLAGS += -Wno-error=format-security -fvisibility=hidden -ffunction-sections -fdata-sections -w -Werror -s -std=c++17
LOCAL_CPPFLAGS += -Wno-error=c++11-narrowing -fms-extensions -fno-rtti -fno-exceptions -fpermissive
LOCAL_LDFLAGS += -Wl,--gc-sections,--strip-all, -llog
LOCAL_ARM_MODE := arm

LOCAL_C_INCLUDES := $(LOCAL_PATH)/
LOCAL_C_INCLUDES += $(LOCAL_PATH)/includes
LOCAL_C_INCLUDES += $(LOCAL_PATH)/includes/curl/curl-android-$(TARGET_ARCH_ABI)/include
LOCAL_C_INCLUDES += $(LOCAL_PATH)/includes/curl/openssl-android-$(TARGET_ARCH_ABI)/include

# Exclude sock64 and libhack sources from ZeroKill wildcard
ALL_CPP := $(wildcard $(LOCAL_PATH)/*.cpp)
CLIENT_SRC_FILES := $(filter-out $(LOCAL_PATH)/Main64.cpp $(LOCAL_PATH)/libhack.cpp $(LOCAL_PATH)/game_reader.cpp $(LOCAL_PATH)/gamereader_so.cpp, $(ALL_CPP))

LOCAL_SRC_FILES := $(CLIENT_SRC_FILES:$(LOCAL_PATH)/%=%)

LOCAL_CPP_FEATURES := exceptions
LOCAL_LDLIBS    := -llog -landroid -lz

LOCAL_STATIC_LIBRARIES := libcurl libssl libcrypto

include $(BUILD_SHARED_LIBRARY)

include $(CLEAR_VARS)
LOCAL_MODULE := libcurl
LOCAL_SRC_FILES := includes/curl/curl-android-$(TARGET_ARCH_ABI)/lib/libcurl.a
include $(PREBUILT_STATIC_LIBRARY)

include $(CLEAR_VARS)
LOCAL_MODULE := libssl
LOCAL_SRC_FILES := includes/curl/openssl-android-$(TARGET_ARCH_ABI)/lib/libssl.a
include $(PREBUILT_STATIC_LIBRARY)

include $(CLEAR_VARS)
LOCAL_MODULE := libcrypto
LOCAL_SRC_FILES := includes/curl/openssl-android-$(TARGET_ARCH_ABI)/lib/libcrypto.a
include $(PREBUILT_STATIC_LIBRARY)
