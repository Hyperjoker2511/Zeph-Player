# PlayBox TV — R8 / ProGuard rules (Batch 1.3).
#
# The old file kept everything (our code + all of media3, compose,
# lifecycle and documentfile), which effectively switched R8 off while
# isMinifyEnabled was true. Most libraries ship their own consumer
# ProGuard rules, so no blanket -keep lines are needed for them.
# The exception is libvlc-all: it ships NO consumer rules, so the
# VLC keep below must live here (2.1.13 — R8 renamed VLC's
# JNI-called methods and VLC could not start at all).
#
# Our own code is all referenced directly — no reflection, no JNI — so
# nothing in com.playbox.tv needs an explicit keep either.
#
# NOTE: verified by the first real release build (CI, 2026-11-22): R8
# caught one missing class (see below) and was fixed with a narrow
# -dontwarn, not a blanket keep. If a future release build fails in
# R8 again, add the narrow rule for that class here.
#
# Batch 2 (1.1.0): jcifs-ng logs through slf4j-api, but no slf4j
# binding ships with it. slf4j-api only references StaticLoggerBinder
# to look for a binding and no-ops without one — R8 still treats the
# missing class as an error, so silence that one warning.
-dontwarn org.slf4j.**

# 2.1.13: KEEP VLC's Java classes AND their methods. libvlcjni.so's
# JNI_OnLoad looks up org.videolan.libvlc methods by exact name and
# signature (GetMethodID/GetStaticMethodID for createStatsFromNative,
# createVideoTrackFromNative, dispatchEventFromNative, nativeNew,
# etc.), and the JVM links the native methods by name too
# (Java_org_videolan_libvlc_*). R8 renamed those methods to single
# letters in 2.1.12, so JNI_OnLoad got NULL and returned JNI_ERR —
# VLC could never start. The libvlc-all AAR ships NO consumer
# ProGuard rules (verified: no proguard.txt in the AAR), so this
# keep must live here. The Load Test app already keeps the same
# classes, which is why it worked while Zeph did not.
-keep class org.videolan.libvlc.** { *; }
