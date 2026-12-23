#include <android/log.h>
#include <elf.h>
#include <fcntl.h>
#include <jni.h>
#include <link.h>
#include <sys/stat.h>
#include <unistd.h>

#include <atomic>
#include <cstdint>
#include <cstdio>
#include <cstring>
#include <ctime>

namespace {

constexpr const char* kTag = "AirPodsHook";
constexpr const char* kFlagPath = "/data/local/tmp/airpods_connect_spoof_004c";
constexpr const char* kStatusPath = "/data/local/tmp/airpods_connect_hook_status";

constexpr uint16_t kOplusVendorId = 0x079A;
constexpr uint16_t kAospDefaultVendorId = 0x001D;
constexpr uint16_t kAppleVendorId = 0x004C;
constexpr uint16_t kVendorIdSourceBtSig = 0x0001;

// Audited ColorOS 17 OnePlus 15 libbluetooth_jni.so GNU Build ID (informational check)
constexpr uint8_t kAuditedBuildId[16] = {
    0x8e, 0x51, 0xbb, 0x20, 0x8f, 0xa7, 0x35, 0xfc,
    0x59, 0x71, 0x20, 0xd6, 0xd2, 0x4e, 0x25, 0x9e,
};

// Matches AOSP/ColorOS tSDP_DI_RECORD layout audited in btif_enable_bluetooth_evt (0x808808)
// and SDP_SetLocalDiRecord (0x98cca8).
struct SdpDiRecord {
    uint16_t vendor;
    uint16_t vendor_id_source;
    uint16_t product;
    uint16_t version;
    uint8_t primary_record;
    char rest[1200];
};

using SdpSetLocalDiRecordFn = uint16_t (*)(const SdpDiRecord*, uint32_t*);

std::atomic<bool> g_installed{false};
std::atomic<SdpSetLocalDiRecordFn> g_orig_sdp_set_local_di_record{nullptr};
char g_build_id_hex[40] = "unknown";

struct BtModuleInfo {
    bool found = false;
    uintptr_t load_bias = 0;
    uintptr_t text_start = 0;
    uintptr_t text_end = 0;
    uintptr_t data_start = 0;
    uintptr_t data_end = 0;
    bool build_id_matches_audited = false;
    char build_id[40] = "unknown";
};

void write_status_file(const char* line) {
    int fd = open(kStatusPath, O_WRONLY | O_CREAT | O_TRUNC, 0644);
    if (fd < 0) {
        return;
    }
    const size_t len = strlen(line);
    ssize_t written = write(fd, line, len);
    (void)written;
    const char nl = '\n';
    written = write(fd, &nl, 1);
    (void)written;
    fchmod(fd, 0644);
    close(fd);
}

int phdr_callback(struct dl_phdr_info* info, size_t /*size*/, void* data) {
    if (!info->dlpi_name || strstr(info->dlpi_name, "libbluetooth_jni.so") == nullptr) {
        return 0;
    }
    auto* out = static_cast<BtModuleInfo*>(data);
    out->found = true;
    out->load_bias = static_cast<uintptr_t>(info->dlpi_addr);

    for (Elf64_Half i = 0; i < info->dlpi_phnum; ++i) {
        const Elf64_Phdr& ph = info->dlpi_phdr[i];
        const uintptr_t seg_start = out->load_bias + static_cast<uintptr_t>(ph.p_vaddr);
        const uintptr_t seg_end = seg_start + static_cast<uintptr_t>(ph.p_memsz);

        if (ph.p_type == PT_LOAD) {
            if ((ph.p_flags & PF_X) != 0 && (ph.p_flags & PF_R) != 0) {
                if (out->text_start == 0 || (seg_end - seg_start) > (out->text_end - out->text_start)) {
                    out->text_start = seg_start;
                    out->text_end = seg_end;
                }
            } else if ((ph.p_flags & PF_W) != 0 && (ph.p_flags & PF_R) != 0) {
                // Writable .data segment holds legacy::sdp::api function pointers
                if (out->data_start == 0 || (seg_end - seg_start) > (out->data_end - out->data_start)) {
                    out->data_start = seg_start;
                    out->data_end = seg_end;
                }
            }
        } else if (ph.p_type == PT_NOTE && ph.p_memsz >= sizeof(Elf64_Nhdr)) {
            const uint8_t* ptr = reinterpret_cast<const uint8_t*>(seg_start);
            const uint8_t* end = reinterpret_cast<const uint8_t*>(seg_end);
            while (ptr + sizeof(Elf64_Nhdr) <= end) {
                Elf64_Nhdr nhdr{};
                memcpy(&nhdr, ptr, sizeof(nhdr));
                const size_t name_aligned = (nhdr.n_namesz + 3u) & ~3u;
                const size_t desc_aligned = (nhdr.n_descsz + 3u) & ~3u;
                const uint8_t* name_ptr = ptr + sizeof(Elf64_Nhdr);
                const uint8_t* desc_ptr = name_ptr + name_aligned;
                if (desc_ptr + desc_aligned > end) {
                    break;
                }
                if (nhdr.n_type == NT_GNU_BUILD_ID && nhdr.n_namesz == 4 &&
                    memcmp(name_ptr, "GNU", 4) == 0 && nhdr.n_descsz > 0 && nhdr.n_descsz <= 16) {
                    for (uint32_t b = 0; b < nhdr.n_descsz; ++b) {
                        snprintf(out->build_id + b * 2, 3, "%02x", desc_ptr[b]);
                    }
                    out->build_id[nhdr.n_descsz * 2] = '\0';
                    if (nhdr.n_descsz == sizeof(kAuditedBuildId) &&
                        memcmp(desc_ptr, kAuditedBuildId, sizeof(kAuditedBuildId)) == 0) {
                        out->build_id_matches_audited = true;
                    }
                }
                ptr = desc_ptr + desc_aligned;
            }
        }
    }
    return 1;
}

bool decode_arm64_bl_target(uintptr_t pc, uint32_t insn, uintptr_t* out_target) {
    if ((insn & 0xFC000000u) != 0x94000000u) {
        return false;
    }
    int32_t imm26 = static_cast<int32_t>(insn & 0x03FFFFFFu);
    if ((imm26 & (1 << 25)) != 0) {
        imm26 |= ~0x03FFFFFF;
    }
    *out_target = static_cast<uintptr_t>(static_cast<intptr_t>(pc) + (static_cast<intptr_t>(imm26) << 2));
    return true;
}

// Verifies an ARM64 function matches SDP_SetLocalDiRecord without modifying executable code:
// - Loads UUID_SERVCLASS_PNP_INFORMATION (0x1200) within the first 24 instructions
// - Passes ATTR_ID_SPECIFICATION_ID (0x0200), ATTR_ID_VENDOR_ID (0x0201), and
//   ATTR_ID_PRODUCT_ID (0x0202) in w1, each followed within 10 instructions by a BL to the
//   exact same SDP_AddAttribute target inside libbluetooth_jni.so's .text segment.
bool verify_sdp_set_local_di_record(
    uintptr_t fn_addr,
    uintptr_t text_start,
    uintptr_t text_end,
    uintptr_t* out_sdp_add_attribute
) {
    if (fn_addr < text_start || fn_addr + 0x280 > text_end || (fn_addr & 3u) != 0) {
        return false;
    }

    const auto* insns = reinterpret_cast<const uint32_t*>(fn_addr);

    bool has_pnp_uuid = false;
    for (size_t i = 0; i < 24; ++i) {
        // mov wN, #0x1200 -> 0x52824000 | rd
        if ((insns[i] & 0x7FFFFFE0u) == 0x52824000u) {
            has_pnp_uuid = true;
            break;
        }
    }
    if (!has_pnp_uuid) {
        return false;
    }

    constexpr uint32_t kAttrMovInsns[3] = {
        0x52804001u,  // mov w1, #0x200 (ATTR_ID_SPECIFICATION_ID)
        0x52804021u,  // mov w1, #0x201 (ATTR_ID_VENDOR_ID)
        0x52804041u,  // mov w1, #0x202 (ATTR_ID_PRODUCT_ID)
    };

    uintptr_t bl_targets[3] = {0, 0, 0};
    for (int attr_idx = 0; attr_idx < 3; ++attr_idx) {
        for (size_t i = 0; i < 160; ++i) {
            if (insns[i] != kAttrMovInsns[attr_idx]) {
                continue;
            }
            for (size_t j = 1; j <= 10 && (i + j) < 170; ++j) {
                uintptr_t target = 0;
                if (decode_arm64_bl_target(fn_addr + (i + j) * 4, insns[i + j], &target) &&
                    target >= text_start && target < text_end) {
                    bl_targets[attr_idx] = target;
                    break;
                }
            }
            if (bl_targets[attr_idx] != 0) {
                break;
            }
        }
        if (bl_targets[attr_idx] == 0) {
            return false;
        }
    }

    if (bl_targets[0] != bl_targets[1] || bl_targets[1] != bl_targets[2]) {
        return false;
    }

    *out_sdp_add_attribute = bl_targets[1];
    return true;
}

uint16_t hook_sdp_set_local_di_record(const SdpDiRecord* p_device_info, uint32_t* p_handle) {
    SdpSetLocalDiRecordFn orig = g_orig_sdp_set_local_di_record.load(std::memory_order_acquire);
    if (!orig) {
        return 0;
    }
    if (!p_device_info) {
        return orig(p_device_info, p_handle);
    }

    if (access(kFlagPath, F_OK) != 0) {
        __android_log_print(ANDROID_LOG_INFO, kTag,
                            "Flag %s absent; passing through vendor=0x%04X untouched",
                            kFlagPath, p_device_info->vendor);
        return orig(p_device_info, p_handle);
    }

    const uint16_t orig_vendor = p_device_info->vendor;
    if (orig_vendor == kOplusVendorId ||
        orig_vendor == kAospDefaultVendorId ||
        (p_device_info->primary_record != 0 && orig_vendor != kAppleVendorId)) {
        SdpDiRecord patched{};
        memcpy(&patched, p_device_info, sizeof(SdpDiRecord));
        patched.vendor = kAppleVendorId;
        patched.vendor_id_source = kVendorIdSourceBtSig;
        patched.product = 0x0000;
        patched.version = 0x0000;

        __android_log_print(
            ANDROID_LOG_INFO, kTag,
            "SDP_SetLocalDiRecord intercepted vendor 0x%04X -> 0x%04X (src=0x%04X, prod=0x%04X, ver=0x%04X)",
            orig_vendor, patched.vendor, patched.vendor_id_source, patched.product, patched.version);

        char status_buf[192];
        snprintf(status_buf, sizeof(status_buf),
                 "ACTIVE:0x004C:orig=0x%04X:build=%s:pid=%d:ts=%ld",
                 orig_vendor, g_build_id_hex, static_cast<int>(getpid()),
                 static_cast<long>(time(nullptr)));
        write_status_file(status_buf);

        return orig(&patched, p_handle);
    }

    return orig(p_device_info, p_handle);
}

}  // namespace

extern "C" JNIEXPORT jstring JNICALL
Java_com_hcw7882_airpodsconnect_xposed_VendorIdHook_nativeInstallHook(
    JNIEnv* env,
    jclass /*clazz*/
) {
    if (g_installed.load(std::memory_order_acquire)) {
        return env->NewStringUTF("ALREADY_ARMED");
    }

    if (access(kFlagPath, F_OK) != 0) {
        return env->NewStringUTF("DISABLED_NO_FLAG");
    }

    BtModuleInfo mod{};
    dl_iterate_phdr(phdr_callback, &mod);
    if (!mod.found || mod.text_start == 0 || mod.data_start == 0 || mod.data_end <= mod.data_start + 16) {
        __android_log_print(ANDROID_LOG_WARN, kTag,
                            "libbluetooth_jni.so not mapped or missing segments; failing open");
        write_status_file("FAIL_OPEN:bt_lib_not_mapped");
        return env->NewStringUTF("FAIL_OPEN:bt_lib_not_mapped");
    }

    snprintf(g_build_id_hex, sizeof(g_build_id_hex), "%s", mod.build_id);

    uintptr_t matched_slot = 0;
    uintptr_t matched_fn = 0;
    uintptr_t matched_add_attr = 0;
    int match_count = 0;

    // Scan writable .data segment for the legacy::sdp::api.device_id.SDP_SetLocalDiRecord pointer.
    // Zero executable .text pages are modified (fully ARM64 BTI & PAC compliant).
    const uintptr_t scan_begin = (mod.data_start + 7u) & ~static_cast<uintptr_t>(7u);
    const uintptr_t scan_end = mod.data_end - sizeof(uintptr_t);
    for (uintptr_t slot = scan_begin; slot <= scan_end; slot += sizeof(uintptr_t)) {
        const uintptr_t candidate = *reinterpret_cast<const uintptr_t*>(slot);
        uintptr_t add_attr_target = 0;
        if (!verify_sdp_set_local_di_record(candidate, mod.text_start, mod.text_end, &add_attr_target)) {
            continue;
        }

        // Cross-verify SDP_AddAttribute pointer also lives in the same SDP API struct within [-0x80, +0x80]
        bool sibling_found = false;
        const uintptr_t win_start = (slot >= scan_begin + 0x80) ? (slot - 0x80) : scan_begin;
        const uintptr_t win_end = (slot + 0x80 <= scan_end) ? (slot + 0x80) : scan_end;
        for (uintptr_t s = win_start; s <= win_end; s += sizeof(uintptr_t)) {
            if (*reinterpret_cast<const uintptr_t*>(s) == add_attr_target) {
                sibling_found = true;
                break;
            }
        }
        if (!sibling_found) {
            continue;
        }

        matched_slot = slot;
        matched_fn = candidate;
        matched_add_attr = add_attr_target;
        ++match_count;
    }

    if (match_count != 1 || matched_slot == 0 || matched_fn == 0) {
        char msg[160];
        snprintf(msg, sizeof(msg), "FAIL_OPEN:matches=%d:build=%s", match_count, mod.build_id);
        __android_log_print(ANDROID_LOG_WARN, kTag, "%s (failing open safely)", msg);
        write_status_file(msg);
        return env->NewStringUTF(msg);
    }

    auto** slot_ptr = reinterpret_cast<SdpSetLocalDiRecordFn*>(matched_slot);
    g_orig_sdp_set_local_di_record.store(reinterpret_cast<SdpSetLocalDiRecordFn>(matched_fn),
                                         std::memory_order_release);
    __atomic_exchange_n(slot_ptr, &hook_sdp_set_local_di_record, __ATOMIC_ACQ_REL);
    g_installed.store(true, std::memory_order_release);

    const uintptr_t slot_off = matched_slot - mod.load_bias;
    const uintptr_t fn_off = matched_fn - mod.load_bias;
    const uintptr_t add_off = matched_add_attr - mod.load_bias;

    char msg[224];
    snprintf(msg, sizeof(msg),
             "ARMED:slot=0x%lx:fn=0x%lx:addAttr=0x%lx:audited=%d:build=%s:pid=%d",
             static_cast<unsigned long>(slot_off),
             static_cast<unsigned long>(fn_off),
             static_cast<unsigned long>(add_off),
             mod.build_id_matches_audited ? 1 : 0,
             mod.build_id,
             static_cast<int>(getpid()));
    __android_log_print(ANDROID_LOG_INFO, kTag, "Installed SDP_SetLocalDiRecord .data hook -> %s", msg);
    write_status_file(msg);
    return env->NewStringUTF(msg);
}
