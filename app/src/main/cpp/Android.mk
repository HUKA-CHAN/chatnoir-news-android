LOCAL_PATH := $(call my-dir)

include $(CLEAR_VARS)
LOCAL_MODULE := curesynth
LOCAL_SRC_FILES := \
    curesynth_jni.c \
    curelib_src/cureaudio.c \
    curelib_src/curebuffer_static.c \
    curelib_src/cureeffect.c \
    curelib_src/curemath.c \
    curelib_src/curemidi.c \
    curelib_src/curesynth.c \
    pcm.c \
    displaytypes.c
LOCAL_C_INCLUDES := $(LOCAL_PATH) $(LOCAL_PATH)/curelib_inc
LOCAL_CFLAGS := -O2 -include stdint.h -Wno-unused-variable -Wno-unused-but-set-variable
LOCAL_LDLIBS := -lm
include $(BUILD_SHARED_LIBRARY)
