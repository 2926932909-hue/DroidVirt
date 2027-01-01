package com.droidvirt.emulator.vm;

import com.droidvirt.emulator.core.QemuArgs;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;

/** Per-VM configuration persisted in vms/<id>/config.json. All image paths are filenames relative to the VM dir. */
public class VmConfig {
    public String id;
    public String name = "Android 虚拟机";
    public int cpuCores = 2;
    public int memoryMb = 2048;
    public String arch = "arm64";
    public String bootMode = QemuArgs.MODE_KERNEL;
    public boolean rootEnabled = false;
    public String rootTarget = "auto"; // auto, boot, init_boot

    public String bootStock = "";
    public String bootPatched = "";
    public String initBootStock = "";
    public String initBootPatched = "";
    public String vendorBoot = "";
    public String vbmeta = "";
    public String dtbo = "";
    public String extraRamdisk = "";
    public String kernelImage = "";
    public String mainDisk = "";
    public String userdataDisk = "";
    public long userdataMb = 8192;
    public List<String> extraDisks = new ArrayList<>();
    public String cmdlineExtra = "androidboot.selinux=permissive androidboot.insecure_adb=1";
    public String displayDevice = "virtio-gpu-pci";
    public boolean rawInitrd = false;
    public boolean keepHardwareCmdline = false;
    public String hardwareValue = "";
    public String cpuModel = "";

    public int vncDisplay = 40;   // TCP port 5900 + vncDisplay
    public int monitorPort = 16445;
    public int adbPort = 15555;
    public long createdAt = System.currentTimeMillis();

    public JSONObject toJson() throws JSONException {
        JSONObject o = new JSONObject();
        o.put("id", id);
        o.put("name", name);
        o.put("cpuCores", cpuCores);
        o.put("memoryMb", memoryMb);
        o.put("arch", arch);
        o.put("bootMode", bootMode);
        o.put("rootEnabled", rootEnabled);
        o.put("rootTarget", rootTarget);
        o.put("bootStock", bootStock);
        o.put("bootPatched", bootPatched);
        o.put("initBootStock", initBootStock);
        o.put("initBootPatched", initBootPatched);
        o.put("vendorBoot", vendorBoot);
        o.put("vbmeta", vbmeta);
        o.put("dtbo", dtbo);
        o.put("extraRamdisk", extraRamdisk);
        o.put("kernelImage", kernelImage);
        o.put("mainDisk", mainDisk);
        o.put("userdataDisk", userdataDisk);
        o.put("userdataMb", userdataMb);
        JSONArray arr = new JSONArray();
        for (String s : extraDisks) arr.put(s);
        o.put("extraDisks", arr);
        o.put("cmdlineExtra", cmdlineExtra);
        o.put("displayDevice", displayDevice);
        o.put("rawInitrd", rawInitrd);
        o.put("keepHardwareCmdline", keepHardwareCmdline);
        o.put("hardwareValue", hardwareValue);
        o.put("cpuModel", cpuModel);
        o.put("vncDisplay", vncDisplay);
        o.put("monitorPort", monitorPort);
        o.put("adbPort", adbPort);
        o.put("createdAt", createdAt);
        return o;
    }

    public static VmConfig fromJson(JSONObject o) {
        VmConfig c = new VmConfig();
        c.id = o.optString("id", "");
        c.name = o.optString("name", "Android 虚拟机");
        c.cpuCores = o.optInt("cpuCores", 2);
        c.memoryMb = o.optInt("memoryMb", 2048);
        c.arch = o.optString("arch", "arm64");
        c.bootMode = o.optString("bootMode", QemuArgs.MODE_KERNEL);
        c.rootEnabled = o.optBoolean("rootEnabled", false);
        c.rootTarget = o.optString("rootTarget", "auto");
        c.bootStock = o.optString("bootStock", "");
        c.bootPatched = o.optString("bootPatched", "");
        c.initBootStock = o.optString("initBootStock", "");
        c.initBootPatched = o.optString("initBootPatched", "");
        c.vendorBoot = o.optString("vendorBoot", "");
        c.vbmeta = o.optString("vbmeta", "");
        c.dtbo = o.optString("dtbo", "");
        c.extraRamdisk = o.optString("extraRamdisk", "");
        c.kernelImage = o.optString("kernelImage", "");
        c.mainDisk = o.optString("mainDisk", "");
        c.userdataDisk = o.optString("userdataDisk", "");
        c.userdataMb = o.optLong("userdataMb", 8192L);
        c.extraDisks = new ArrayList<>();
        JSONArray arr = o.optJSONArray("extraDisks");
        if (arr != null) for (int i = 0; i < arr.length(); i++) c.extraDisks.add(arr.optString(i, ""));
        c.cmdlineExtra = o.optString("cmdlineExtra", "androidboot.selinux=permissive androidboot.insecure_adb=1");
        c.displayDevice = o.optString("displayDevice", "virtio-gpu-pci");
        c.rawInitrd = o.optBoolean("rawInitrd", false);
        c.keepHardwareCmdline = o.optBoolean("keepHardwareCmdline", false);
        c.hardwareValue = o.optString("hardwareValue", "");
        c.cpuModel = o.optString("cpuModel", "");
        c.vncDisplay = o.optInt("vncDisplay", 40);
        c.monitorPort = o.optInt("monitorPort", 16445);
        c.adbPort = o.optInt("adbPort", 15555);
        c.createdAt = o.optLong("createdAt", System.currentTimeMillis());
        return c;
    }
}
