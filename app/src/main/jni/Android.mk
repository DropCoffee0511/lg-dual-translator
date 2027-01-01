LOCAL_PATH := $(call my-dir)
include $(CLEAR_VARS)
LOCAL_MODULE := logguard
LOCAL_SRC_FILES := logguard.c
LOCAL_LDLIBS := -ldl
include $(BUILD_SHARED_LIBRARY)
