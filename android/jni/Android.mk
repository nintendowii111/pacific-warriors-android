# The build script lays out, next to this file: SDL/ SDL_ttf/ (sources),
# inc/SDL2/ (their headers), gen/ (the lifted game), pcrecomp/ and host/.
PW_ROOT := $(call my-dir)
include $(PW_ROOT)/SDL/Android.mk
include $(PW_ROOT)/SDL_ttf/Android.mk

LOCAL_PATH := $(PW_ROOT)
include $(CLEAR_VARS)
LOCAL_MODULE := main
HLE := pcrecomp/runtime/win32hle
LOCAL_SRC_FILES := host/pw_android.c host/pw_core.c host/pw_gles.c \
  $(patsubst $(LOCAL_PATH)/%,%,$(wildcard $(LOCAL_PATH)/gen/recomp_0*.c)) gen/recomp_dispatch.c \
  $(patsubst $(LOCAL_PATH)/%,%,$(filter-out %_selftest.c,$(wildcard $(LOCAL_PATH)/$(HLE)/*.c)))
LOCAL_C_INCLUDES := $(LOCAL_PATH)/inc $(LOCAL_PATH)/inc/SDL2 $(LOCAL_PATH)/pcrecomp/runtime/recomp32 \
  $(LOCAL_PATH)/$(HLE) $(LOCAL_PATH)/gen $(LOCAL_PATH)/host
# char is signed on the x86 the game was written for, unsigned on ARM
LOCAL_CFLAGS := -O2 -w -fsigned-char -fno-strict-aliasing -D_GNU_SOURCE
LOCAL_LDFLAGS := -Wl,--wrap=sub_00480000 -Wl,--wrap=sub_0047FD10 -Wl,--wrap=sub_00441A70
LOCAL_SHARED_LIBRARIES := SDL2 SDL2_ttf
LOCAL_LDLIBS := -llog -lm -lGLESv3 -lEGL -ldl
include $(BUILD_SHARED_LIBRARY)
