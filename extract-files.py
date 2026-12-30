#!/usr/bin/env -S PYTHONPATH=../../../tools/extract-utils python3
#
# SPDX-FileCopyrightText: The LineageOS Project
# SPDX-License-Identifier: Apache-2.0
#

import re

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


def st54l_conf_to_bin(ctx, file, file_path, *args, **kwargs):
    with open(file_path, 'rb') as f:
        text = f.read().decode('utf-8', errors='ignore')

    crc_match = re.search(r'REM\s+Script\s+CRC\s+is\s+([0-9A-Fa-f]{4})', text)
    if not crc_match:
        raise ValueError(f'Script CRC not found in {file_path}')

    out = bytearray(bytes.fromhex(crc_match.group(1)))
    for line in text.splitlines():
        s = line.strip()
        if s.startswith('NCI_SEND_PROP,'):
            parts = s.split(',', 3)
            if parts[1].strip().upper() != '0F' or parts[2].strip().upper() != '02':
                raise ValueError(f'Unexpected NCI_SEND_PROP header in {file_path}: {s}')
            payload = bytes.fromhex(parts[3].replace(' ', ''))
            if len(payload) > 0xFF:
                raise ValueError(f'NCI_SEND_PROP payload too long ({len(payload)} bytes)')
            out.extend((0x2F, 0x02, len(payload)))
            out.extend(payload)

    with open(file_path, 'wb') as f:
        f.write(out)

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
    'vendor/etc/audio/sku_tuna/resourcemanager_tuna_qrd.xml': blob_fixup()
        .regex_replace('get_module_version="true"', 'get_module_version="false"'),
    'vendor/lib64/hw/libaudiocorehal.qti.so': blob_fixup()
        .add_needed('libpal_haptics_shim.so')
        # StreamOutPrimary::configure(): replace Nothing's early-return haptics stub
        # (streamType == 9) with a branch to the overwritten log block below.
        .sig_replace(
            'e1 f8 ff d0 21 0c 0b 91 80 00 80 52 9f 05 01 94'
            ' a0 4f 00 37 9f a6 01 f9 d6 2d 00 b5 6b ff ff 17',
            '81 02 00 14 1f 20 03 d5 1f 20 03 d5 1f 20 03 d5'
            ' 1f 20 03 d5 1f 20 03 d5 1f 20 03 d5 1f 20 03 d5',
        )
        # Overwrite the unreachable "pal channel info not support for haptics stream"
        # log block to compute haptic channel count, set PAL_STREAM_HAPTICS (22),
        # call pal_stream_open(), clear mPalHandle on failure, and resume configure().
        .sig_replace(
            '3f 03 01 94 f7 03 00 aa 18 00 40 b9 e1 f8 ff f0'
            ' 21 28 3b 91 e4 f8 ff b0 84 0c 0b 91 e0 63 01 91'
            ' 22 90 80 52 83 00 80 52 05 00 80 12 1c 03 01 94'
            ' e0 63 01 91 20 03 01 94 21 f9 ff 90 21 38 1c 91'
            ' 22 01 80 52 aa 02 fe 97 88 62 51 39 89 36 42 f9'
            ' 8c 66 11 91 8a 32 42 f9 0b fd 41 d3 1f 01 00 72',
            '88 22 42 f9 08 11 40 b9 08 05 03 12 09 7d 1d 53'
            ' 2a 01 00 12 49 05 49 0b 89 62 03 b9 69 3a 01 79'
            ' 08 05 60 b2 a8 03 1c f8 c8 02 80 52 68 02 00 b9'
            ' e0 03 13 aa e1 03 1f 2a e2 03 1f aa e3 03 1f 2a'
            ' e4 03 1f aa e5 03 1f aa e6 03 1f aa 87 22 0d 91'
            ' 7b 0a 01 94 40 00 00 34 9f a6 01 f9 81 fd ff 17',
        ),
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
    'vendor/etc/media_codecs_tuna_v0.xml': blob_fixup()
        .regex_replace(
            r'(<Include href="media_codecs_c2_audio\.xml" />\n)(?!\s*<Include href="media_codecs_dolby_audio\.xml" />)',
            r'\1    <Include href="media_codecs_dolby_audio.xml" />\n',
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
        # mc::MorphoEISWrapper::init(): change memset size from 0x10 (mov x11, #0x10)
        # to 0x30 (mov x11, #0x30) so [this + 0x298] is zeroed before deinit() frees it.
        .sig_replace(
            'aa 03 1c f8 bf c3 1b b8 0b 02 80 d2 ab 03 1b f8 a0 83 5c f8 a1 c3 5b b8',
            'aa 03 1c f8 bf c3 1b b8 0b 06 80 d2 ab 03 1b f8 a0 83 5c f8 a1 c3 5b b8',
        ),
    'vendor/lib64/libsensor_extension.so': blob_fixup()
        # noth_sensor_extension_create_client(): replace the success __android_log_print
        # call after qmi_client_register_error_cb() with stur xzr stores zeroing the
        # uninitialized mutex/condvar state words at [x21 + 0x1c/0x44/0x74].
        .binary_regex_replace(
            (
                b'\xe2\xff\xff\xd0\x42\x44\x05\x91\x80\x00'
                b'\x80\x52\xe3\x03\x13\xaa\xe2\x06\x00\x94'
            ),
            (
                b'\xbf\xc2\x01\xf8\xbf\x42\x04\xf8\xbf\x42'
                b'\x07\xf8\x1f\x20\x03\xd5\x1f\x20\x03\xd5'
            ),
        ),
    'vendor/lib64/soundfx/libquasar.so': blob_fixup()
        .replace_needed('libtinyxml2.so', 'libtinyxml2-v34.so')
        # QuasarImpl::createContext(): redirect aligned operator new(0x680, 0x80)
        # to the zero-initializing helper placed in the .text padding cave below.
        .sig_replace(
            '00 d0 80 52 f6 03 01 aa 01 10 80 52 f5 03 02 2a 30 5e 01 94',
            '00 d0 80 52 f6 03 01 aa 01 10 80 52 f5 03 02 2a 3e 7e 00 94',
        )
        # .text padding cave: PAC-protected helper that calls operator new(0x680, 0x80)
        # and zeroes the entire 0x680-byte allocation so quasarContext's _UBR* handle
        # is NULL instead of stale heap garbage when init_params() checks it.
        .sig_replace(
            'c8 16 40 f9 a9 83 5f f8 1f 01 09 eb 80 f5 ff 54 b9 ff ff 17 ' + ' '.join(['00'] * 80),
            'c8 16 40 f9 a9 83 5f f8 1f 01 09 eb 80 f5 ff 54 b9 ff ff 17 ' + ' '.join(['00'] * 28)
            + ' 3f 23 03 d5 fd 7b bf a9 fd 03 00 91 ef df 00 94'
            + ' c0 00 00 b4 e1 03 00 aa 02 d0 80 52 3f 7c 81 a8'
            + ' 42 40 00 71 c1 ff ff 54 fd 7b c1 a8 bf 23 03 d5'
            + ' c0 03 5f d6',
        ),
    'system_ext/lib64/libofflineproc_jni.so': blob_fixup()
        .add_needed('libofflineproc_shim.so'),
    'vendor/etc/init/vendor.noth.hardware.camera-service.rc': blob_fixup()
        .regex_replace(r'\bNtCamAlgoCapacity\b', 'CameraServiceCapacity'),
    (
        'vendor/etc/libnfc-hal-st.conf',
        'vendor/etc/libnfc-hal-st-JPN.conf',
    ): blob_fixup()
        .regex_replace(r'st54l_(?:felica_)?conf\.txt', 'st54l_conf.bin'),
    'vendor/firmware/st54l_conf.bin': blob_fixup()
        .call(st54l_conf_to_bin, need_tmp_dir=False),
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
