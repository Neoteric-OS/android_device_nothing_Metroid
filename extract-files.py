#!/usr/bin/env -S PYTHONPATH=../../../tools/extract-utils python3
#
# SPDX-FileCopyrightText: The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#

from extract_utils.fixups_blob import (
    blob_fixup,
    blob_fixups_user_type,
)
from extract_utils.fixups_lib import (
    lib_fixups,
    lib_fixups_user_type,
)
from extract_utils.main import (
    ExtractUtils,
    ExtractUtilsModule,
)

namespace_imports = [
    'device/nothing/Metroid',
    'hardware/qcom-caf/sm8750',
]

blob_fixups: blob_fixups_user_type = {
    'vendor/bin/init.kernel.post_boot-memory.sh': blob_fixup()
        .regex_replace('#configure_zram', 'configure_zram'),
    (
        'vendor/bin/hw/android.hardware.security.keymint-service-spu-qti',
        'vendor/lib64/libspukeymint.so',
    ): blob_fixup()
        .replace_needed(
            'android.hardware.security.sharedsecret-V2-ndk.so',
            'android.hardware.security.sharedsecret-V1-ndk.so',
        ),
    (
        'vendor/bin/hw/audiohalservice.qti',
        'vendor/bin/hw/vendor.qti.hardware.display.composer-service',
        'vendor/lib64/camera/components/com.arcsoft.node.motiondetect.so',
        'vendor/lib64/hw/camera.qcom.so',
        'vendor/lib64/hw/libaudioeffecthal.qti.so',
        'vendor/lib64/libcamerapoweroptfeature.so',
        'vendor/lib64/libcamxcoreutils.so',
        'vendor/lib64/libcamxods.so',
        'vendor/lib64/libsdmclient.so',
    ): blob_fixup()
        .replace_needed('libtinyxml2.so', 'libtinyxml2-v34.so'),
    'vendor/etc/audio/audio_module_config_primary.xml': blob_fixup()
        .regex_replace(r'[ \t]*<mixPort name="haptics_out"[^>]*>[\s\S]*?</mixPort>\r?\n', '')
        .regex_replace(',haptics_out', ''),
    'vendor/etc/audio/sku_tuna/resourcemanager_tuna_qrd.xml': blob_fixup()
        .regex_replace('get_module_version="true"', 'get_module_version="false"')
        .regex_replace('<param concurrent_capture="false" />', '<param concurrent_capture="true" />'),
    'vendor/etc/camera/camxoverridesettings.txt': blob_fixup()
        .regex_replace('maxNonHfrFps=30', 'maxNonHfrFps=60'),
    'vendor/etc/init/hw/init.qcom.rc': blob_fixup()
        .regex_replace(r'[\t ]*interface vendor\.qti\.hardware\.wigig\.netperftuner@1\.0::INetPerfTuner default\r?\n', ''),
    'vendor/etc/init/qms.rc': blob_fixup()
        .regex_replace(
            r'(service\s+vendor\.qms\s+/vendor/bin/qms\s*\n)(?!\s*user root\b)',
            r'\1    user root\n',
        ),
    'vendor/etc/init/vendor.dpmd.rc': blob_fixup()
        .regex_replace(
            r'(service\s+vendor\.dpmd\s+/vendor/bin/vendor\.dpmd\s*\n)(?!\s*user root\b)',
            r'\1    user root\n',
        ),
    'vendor/etc/seccomp_policy/c2audio.vendor.ext-arm64.policy': blob_fixup()
        .add_line_if_missing('setsockopt: 1')
        .add_line_if_missing('lseek: 1'),
    'vendor/etc/seccomp_policy/gnss@2.0-qsap-location.policy': blob_fixup()
        .add_line_if_missing('sched_get_priority_min: 1')
        .add_line_if_missing('sched_get_priority_max: 1')
        .add_line_if_missing('lseek: 1'),
    (
        'vendor/etc/seccomp_policy/atfwd@2.0.policy',
        'vendor/etc/seccomp_policy/c2audio.vendor.ext-arm.policy',
        'vendor/etc/seccomp_policy/codec2.vendor.ext-arm64.policy',
        'vendor/etc/seccomp_policy/gnss@2.0-edgnss-daemon.policy',
        'vendor/etc/seccomp_policy/gnss@2.0-xtra-daemon.policy',
        'vendor/etc/seccomp_policy/qesdksec.policy',
        'vendor/etc/seccomp_policy/qti-systemd.policy',
        'vendor/etc/seccomp_policy/syshealthmon.policy',
    ): blob_fixup()
        .add_line_if_missing('lseek: 1'),
    (
        'vendor/lib64/libagm.so',
        'vendor/lib64/libar-pal.so',
        'vendor/lib64/libfmpal.so',
        'vendor/lib64/libhfp_pal.so',
        'vendor/lib64/libmcs.so',
    ): blob_fixup()
        .replace_needed('libaudioroute.so', 'libaudioroute-v34.so'),
    'vendor/lib64/camera/components/com.qti.node.gme.so': blob_fixup()
        .sig_replace(
            'aa 03 1c f8 bf c3 1b b8 0b 02 80 d2 ab 03 1b f8 a0 83 5c f8 a1 c3 5b b8',
            'aa 03 1c f8 bf c3 1b b8 0b 06 80 d2 ab 03 1b f8 a0 83 5c f8 a1 c3 5b b8',
        ),
    'vendor/lib64/libsensor_extension.so': blob_fixup()
        .binary_regex_replace(
            (
                b'\xe2\xff\xff\xd0\x42\x8c\x06\x91\x80\x00'
                b'\x80\x52\xe3\x03\x13\xaa\x6e\x07\x00\x94'
            ),
            (
                b'\xbf\xc2\x01\xf8\xbf\x42\x04\xf8\xbf\x42'
                b'\x07\xf8\x1f\x20\x03\xd5\x1f\x20\x03\xd5'
            ),
        ),
    'vendor/lib64/soundfx/libquasar.so': blob_fixup()
        .replace_needed('libtinyxml2.so', 'libtinyxml2-v34.so')
        .sig_replace(
            '00 d0 80 52 f6 03 01 aa 01 10 80 52 f5 03 02 2a 98 5d 01 94',
            '00 d0 80 52 f6 03 01 aa 01 10 80 52 f5 03 02 2a 3e 7e 00 94',
        )
        .sig_replace(
            'c8 16 40 f9 a9 83 5f f8 1f 01 09 eb 80 f5 ff 54 b9 ff ff 17 ' + ' '.join(['00'] * 80),
            'c8 16 40 f9 a9 83 5f f8 1f 01 09 eb 80 f5 ff 54 b9 ff ff 17 ' + ' '.join(['00'] * 28)
            + ' 3f 23 03 d5 fd 7b bf a9 fd 03 00 91 57 df 00 94'
            + ' c0 00 00 b4 e1 03 00 aa 02 d0 80 52 3f 7c 81 a8'
            + ' 42 40 00 71 c1 ff ff 54 fd 7b c1 a8 bf 23 03 d5'
            + ' c0 03 5f d6',
        ),
    'system_ext/lib64/libofflineproc_jni.so': blob_fixup()
        .add_needed('libofflineproc_shim.so'),
    'vendor/etc/init/vendor.noth.hardware.camera-service.rc': blob_fixup()
        .regex_replace(r'\bNtCamAlgoCapacity\b', 'CameraServiceCapacity'),
    'vendor/lib64/libntcamskia.so': blob_fixup()
        .add_needed('libnativewindow.so'),
}  # fmt: skip

module = ExtractUtilsModule(
    'Metroid',
    'nothing',
    blob_fixups=blob_fixups,
    lib_fixups=lib_fixups,
    namespace_imports=namespace_imports,
    add_firmware_proprietary_file=True,
)

if __name__ == '__main__':
    utils = ExtractUtils.device(module)
    utils.run()
