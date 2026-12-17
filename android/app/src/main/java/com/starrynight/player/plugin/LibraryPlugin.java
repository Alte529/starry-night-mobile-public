package com.starrynight.player.plugin;

import android.content.Intent;
import android.net.Uri;
import androidx.activity.result.ActivityResult;
import androidx.documentfile.provider.DocumentFile;
import com.getcapacitor.JSArray;
import com.getcapacitor.JSObject;
import com.getcapacitor.Plugin;
import com.getcapacitor.PluginCall;
import com.getcapacitor.annotation.ActivityCallback;
import com.getcapacitor.annotation.CapacitorPlugin;
import com.getcapacitor.PluginMethod;
import android.media.MediaMetadataRetriever;
import android.util.Base64;
import android.content.res.AssetManager;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * 曲库持久化与文件导入（支持多曲库）：
 * 索引文件 {@code libraries.json} 记录所有曲库与当前库；
 * 每首歌独立文件夹（音频 + cover-cut.png + lyrics.lrc），归在所属曲库目录下。
 */
@CapacitorPlugin(name = "LibraryPlugin")
public class LibraryPlugin extends Plugin {

    private static final String INDEX_FILE = "libraries.json";
    private static final String LIB_FILE = "library.json";
    private static final String DEFAULT_DIR = "tracks";

    private File filesDir() { return getContext().getFilesDir(); }

    // ---- 多库索引 ----

    private File indexFile() { return new File(filesDir(), INDEX_FILE); }

    private JSONObject readIndex() {
        File f = indexFile();
        if (f.exists()) {
            try {
                JSONObject idx = readJsonFile(f);
                if (!idx.has("libraries")) idx.put("libraries", new JSONArray());
                if (!idx.has("currentId")) {
                    JSONArray libs = idx.optJSONArray("libraries");
                    idx.put("currentId", libs != null && libs.length() > 0 ? libs.optJSONObject(0).optString("id", "") : "");
                }
                return idx;
            } catch (Exception corrupt) {
                // 索引损坏：保留磁盘原文件不覆盖，返回内存默认索引，避免二次写盘丢库
                JSONObject idx = new JSONObject();
                JSONArray libs = new JSONArray();
                JSONObject def = new JSONObject();
                try {
                    def.put("id", "lib_default");
                    def.put("name", "默认曲库");
                    def.put("dir", DEFAULT_DIR);
                    libs.put(def);
                    idx.put("currentId", "lib_default");
                    idx.put("libraries", libs);
                } catch (Exception ignored) {}
                return idx;
            }
        }
        // 首次初始化：默认曲库，目录沿用 tracks；迁移旧版本根目录库文件
        JSONObject idx = new JSONObject();
        JSONArray libs = new JSONArray();
        JSONObject def = new JSONObject();
        try {
            def.put("id", "lib_default");
            def.put("name", "默认曲库");
            def.put("dir", DEFAULT_DIR);
            libs.put(def);
            idx.put("currentId", "lib_default");
            idx.put("libraries", libs);
            migrateLegacyLibrary(def);
            writeJsonFile(indexFile(), idx);
        } catch (Exception ignored) {}
        return idx;
    }

    private void writeIndex(JSONObject idx) throws Exception {
        writeJsonFile(indexFile(), idx);
    }

    /** 迁移旧版本：根目录 library.json 落到默认曲库目录 tracks/library.json。 */
    private void migrateLegacyLibrary(JSONObject def) {
        File legacy = new File(filesDir(), LIB_FILE);
        if (!legacy.exists()) return;
        try {
            JSONObject old = readJsonFile(legacy);
            File dir = new File(filesDir(), def.optString("dir", DEFAULT_DIR));
            dir.mkdirs();
            writeJsonFile(new File(dir, LIB_FILE), old);
            legacy.delete();
        } catch (Exception ignored) {}
    }

    private JSONObject currentEntry(JSONObject idx) {
        String cur = idx.optString("currentId", "");
        JSONArray libs = idx.optJSONArray("libraries");
        if (libs != null) {
            for (int i = 0; i < libs.length(); i++) {
                JSONObject e = libs.optJSONObject(i);
                if (e != null && cur.equals(e.optString("id", ""))) return e;
            }
        }
        return libs != null && libs.length() > 0 ? libs.optJSONObject(0) : null;
    }

    private File curDir(JSONObject idx) {
        JSONObject e = currentEntry(idx);
        String dir = e != null ? e.optString("dir", DEFAULT_DIR) : DEFAULT_DIR;
        File f = new File(filesDir(), dir);
        if (!f.exists()) f.mkdirs();
        return f;
    }

    private File curLibraryFile(JSONObject idx) { return new File(curDir(idx), LIB_FILE); }

    // ---- 内置种子曲库：全新安装首启从 assets 拷到私有目录，已有库不覆盖 ----

    private void ensureSeedLibrary() {
        if (indexFile().exists()) return;
        AssetManager am = getContext().getAssets();
        try {
            copyAssetDir(am, "seed_library", filesDir());
        } catch (Exception e) {
            // 拷贝失败则走空库，不阻断启动
        }
        readIndex(); // 触发旧根库文件迁移
    }

    private void copyAssetDir(AssetManager am, String assetPath, File dstDir) throws IOException {
        String[] children = am.list(assetPath);
        if (children == null) return;
        for (String child : children) {
            String childAsset = assetPath + "/" + child;
            String[] sub = am.list(childAsset);
            File dst = new File(dstDir, child);
            if (sub != null && sub.length > 0) {
                dst.mkdirs();
                copyAssetDir(am, childAsset, dst);
            } else {
                if (dst.getParentFile() != null) dst.getParentFile().mkdirs();
                InputStream in = am.open(childAsset);
                FileOutputStream out = new FileOutputStream(dst);
                byte[] buf = new byte[8192];
                int n;
                while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                out.flush();
                out.close();
                in.close();
            }
        }
    }

    // ---- 持久化读写（当前曲库）----

    private JSONObject defaultLibrary() {
        JSONObject o = new JSONObject();
        try {
            o.put("name", "默认曲库");
            o.put("tracks", new JSONArray());
        } catch (Exception ignored) {}
        return o;
    }

    private JSONObject readLibrary() {
        JSONObject idx = readIndex();
        try {
            File f = curLibraryFile(idx);
            if (f.exists()) {
                JSONObject obj = readJsonFile(f);
                if (!obj.has("tracks")) obj.put("tracks", new JSONArray());
                return obj;
            }
        } catch (Exception e) {
            return defaultLibrary();
        }
        return defaultLibrary();
    }

    private void writeLibrary(JSONObject lib) throws Exception {
        JSONObject idx = readIndex();
        writeJsonFile(curLibraryFile(idx), lib);
    }

    private List<JSONObject> trackList(JSONObject lib) {
        List<JSONObject> list = new ArrayList<>();
        JSONArray arr = lib.optJSONArray("tracks");
        if (arr != null) {
            for (int i = 0; i < arr.length(); i++) {
                list.add(arr.optJSONObject(i));
            }
        }
        return list;
    }

    // ---- 插件方法：多库 ----

    @PluginMethod
    public void listLibraries(PluginCall call) {
        try {
            JSONObject idx = readIndex();
            JSONArray libs = idx.optJSONArray("libraries");
            JSArray out = new JSArray();
            if (libs != null) {
                for (int i = 0; i < libs.length(); i++) {
                    JSONObject e = libs.optJSONObject(i);
                    if (e == null) continue;
                    File dir = new File(filesDir(), e.optString("dir", DEFAULT_DIR));
                    JSONObject lib = new JSONObject();
                    int count = 0;
                    if (new File(dir, LIB_FILE).exists()) {
                        lib = readJsonFile(new File(dir, LIB_FILE));
                        JSONArray arr = lib.optJSONArray("tracks");
                        count = arr != null ? arr.length() : 0;
                    }
                    JSObject o = new JSObject();
                    o.put("id", e.optString("id", ""));
                    o.put("name", e.optString("name", "未命名曲库"));
                    o.put("count", count);
                    out.put(o);
                }
            }
            JSObject res = new JSObject();
            res.put("currentId", idx.optString("currentId", ""));
            res.put("libraries", out);
            call.resolve(res);
        } catch (Exception e) {
            JSObject res = new JSObject();
            res.put("currentId", "");
            res.put("libraries", new JSArray());
            call.resolve(res);
        }
    }

    @PluginMethod
    public void createLibrary(PluginCall call) {
        String name = sanitize(call.getString("name", ""));
        if (name.isEmpty()) name = "新曲库";
        try {
            JSONObject idx = readIndex();
            String id = "lib_" + (System.currentTimeMillis() % 1000000000L);
            String dir = "tracks_" + id;
            File folder = new File(filesDir(), dir);
            folder.mkdirs();
            JSONObject lib = defaultLibrary();
            lib.put("name", name);
            writeJsonFile(new File(folder, LIB_FILE), lib);

            JSONObject entry = new JSONObject();
            entry.put("id", id);
            entry.put("name", name);
            entry.put("dir", dir);
            JSONArray libs = idx.optJSONArray("libraries");
            if (libs == null) libs = new JSONArray();
            libs.put(entry);
            idx.put("libraries", libs);
            idx.put("currentId", id);
            writeIndex(idx);

            JSObject res = new JSObject();
            res.put("id", id);
            res.put("name", name);
            res.put("tracks", new JSArray());
            call.resolve(res);
        } catch (Exception e) {
            call.reject("新建曲库失败: " + e.getMessage());
        }
    }

    @PluginMethod
    public void switchLibrary(PluginCall call) {
        String id = call.getString("id", "");
        try {
            JSONObject idx = readIndex();
            JSONArray libs = idx.optJSONArray("libraries");
            boolean found = false;
            if (libs != null) {
                for (int i = 0; i < libs.length(); i++) {
                    JSONObject e = libs.optJSONObject(i);
                    if (e != null && id.equals(e.optString("id", ""))) { found = true; break; }
                }
            }
            if (!found) { call.reject("曲库不存在"); return; }
            idx.put("currentId", id);
            writeIndex(idx);
            call.resolve();
        } catch (Exception e) {
            call.reject("切换曲库失败: " + e.getMessage());
        }
    }

    // ---- 插件方法：当前库曲目 ----

    @PluginMethod
    public void getLibrary(PluginCall call) {
        try {
            ensureSeedLibrary();
            JSONObject idx = readIndex();
            JSONObject lib = readLibrary();
            JSONArray tracks = lib.optJSONArray("tracks");
            boolean changed = false;
            if (tracks != null) {
                for (int i = 0; i < tracks.length(); i++) {
                    JSONObject t = tracks.optJSONObject(i);
                    if (t == null) continue;
                    if (t.optLong("duration", 0) <= 0) {
                        File audio = new File(filesDir(), t.optString("src", ""));
                        if (audio.exists()) {
                            long d = readDuration(audio);
                            if (d > 0) { t.put("duration", d); changed = true; }
                        }
                    }
                }
            }
            if (changed) writeLibrary(lib);
            JSObject res = new JSObject();
            res.put("id", idx.optString("currentId", ""));
            res.put("name", lib.optString("name", "默认曲库"));
            JSArray arr = new JSArray();
            for (JSONObject t : trackList(lib)) {
                arr.put(enrich(t));
            }
            res.put("tracks", arr);
            call.resolve(res);
        } catch (Exception e) {
            JSObject res = new JSObject();
            res.put("name", "默认曲库");
            res.put("tracks", new JSArray());
            call.resolve(res);
        }
    }

    @PluginMethod
    public void stats(PluginCall call) {
        JSONObject lib = readLibrary();
        long bytes = 0;
        List<JSONObject> tracks = trackList(lib);
        for (JSONObject t : tracks) {
            bytes += fileSize(t.optString("src", ""));
            bytes += fileSize(t.optString("cover", ""));
            bytes += fileSize(t.optString("lyric", ""));
        }
        JSObject res = new JSObject();
        res.put("count", tracks.size());
        res.put("bytes", bytes);
        call.resolve(res);
    }

    @PluginMethod
    public void validate(PluginCall call) {
        try {
            JSONObject lib = readLibrary();
            List<JSONObject> tracks = trackList(lib);
            JSONArray missing = new JSONArray();
            for (JSONObject t : tracks) {
                boolean ok = fileExists(t.optString("src", ""))
                        && fileExists(t.optString("cover", ""))
                        && fileExists(t.optString("lyric", ""));
                if (!ok) missing.put(t.optString("id", ""));
            }
            JSObject res = new JSObject();
            res.put("valid", missing.length() == 0);
            res.put("missing", new JSArray(missing));
            call.resolve(res);
        } catch (Exception e) {
            call.reject("校验失败: " + e.getMessage());
        }
    }

    @PluginMethod
    public void removeTrack(PluginCall call) {
        String id = call.getString("id", "");
        try {
            JSONObject lib = readLibrary();
            JSONArray arr = lib.optJSONArray("tracks");
            JSONArray kept = new JSONArray();
            if (arr != null) {
                for (int i = 0; i < arr.length(); i++) {
                    JSONObject t = arr.optJSONObject(i);
                    if (t != null && String.valueOf(t.opt("id")).equals(id)) {
                        deleteTrackFolder(t);
                    } else {
                        kept.put(t);
                    }
                }
            }
            lib.put("tracks", kept);
            writeLibrary(lib);
            call.resolve();
        } catch (Exception e) {
            call.reject("删除失败: " + e.getMessage());
        }
    }

    /** 按前端传来的曲目 id 新顺序重排当前库，写回 library.json；未列出的曲目追加末尾。 */
    @PluginMethod
    public void reorderTracks(PluginCall call) {
        try {
            JSArray idsArr = call.getArray("ids");
            JSONObject lib = readLibrary();
            List<JSONObject> all = trackList(lib);
            Map<String, JSONObject> byId = new HashMap<>();
            for (JSONObject t : all) byId.put(String.valueOf(t.opt("id")), t);
            JSONArray ordered = new JSONArray();
            Set<String> seen = new HashSet<>();
            if (idsArr != null) {
                for (int i = 0; i < idsArr.length(); i++) {
                    String id = String.valueOf(idsArr.get(i));
                    if (byId.containsKey(id) && !seen.contains(id)) {
                        ordered.put(byId.get(id));
                        seen.add(id);
                    }
                }
            }
            for (JSONObject t : all) {
                String id = String.valueOf(t.opt("id"));
                if (!seen.contains(id)) ordered.put(t);
            }
            lib.put("tracks", ordered);
            writeLibrary(lib);
            JSArray out = new JSArray();
            for (JSONObject t : trackList(lib)) out.put(enrich(t));
            JSObject res = new JSObject();
            res.put("tracks", out);
            call.resolve(res);
        } catch (Exception e) {
            call.reject("排序失败: " + e.getMessage());
        }
    }

    // ---- SAF 选择：音频 / 封面 / 歌词 / 文件夹 ----

    @PluginMethod
    public void pickAudio(PluginCall call) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("audio/*");
        startActivityForResult(call, intent, "onAudioPicked");
    }

    @ActivityCallback
    private void onAudioPicked(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != android.app.Activity.RESULT_OK || result.getData() == null) {
            call.reject("未选择音频文件");
            return;
        }
        Uri uri = result.getData().getData();
        if (uri == null) { call.reject("无法读取所选文件"); return; }
        try {
            String[] meta = readMeta(uri);
            String title = sanitize(meta[0]);
            String artist = sanitize(meta[1]);
            if (title.isEmpty()) title = "未知曲目";
            if (artist.isEmpty()) artist = "未知艺术家";
            long duration = meta[2].isEmpty() ? 0 : Long.parseLong(meta[2]);

            String folderName = artist + " - " + title;
            File folder = new File(curDir(readIndex()), folderName);
            if (!folder.exists()) folder.mkdirs();

            String origName = displayName(uri);
            String ext = extension(origName);
            String audioName = folderName + (ext.isEmpty() ? "" : "." + ext);
            File audioFile = new File(folder, audioName);
            copyUri(uri, audioFile);

            JSONObject lib = readLibrary();
            JSONArray tracks = lib.optJSONArray("tracks");
            long nextId = 1;
            if (tracks != null) {
                for (int i = 0; i < tracks.length(); i++) {
                    JSONObject t = tracks.optJSONObject(i);
                    if (t != null) nextId = Math.max(nextId, t.optLong("id", 0) + 1);
                }
            }
            String dirName = folder.getParentFile() != null ? folder.getParentFile().getName() : DEFAULT_DIR;
            String relBase = dirName + File.separator + folderName + File.separator;
            JSONObject track = new JSONObject();
            track.put("id", nextId);
            track.put("title", title);
            track.put("artist", artist);
            track.put("duration", duration);
            track.put("src", relBase + audioName);
            track.put("cover", "");
            track.put("lyric", "");
            tracks.put(track);
            lib.put("tracks", tracks);
            writeLibrary(lib);

            call.resolve(enrich(track));
        } catch (Exception e) {
            call.reject("导入音频失败: " + e.getMessage());
        }
    }

    @PluginMethod
    public void pickCover(PluginCall call) {
        // 目标曲目 id 随 PluginCall 参数保存，回调里再取；回调名必须是固定方法名
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("image/*");
        startActivityForResult(call, intent, "onCoverPicked");
    }

    @ActivityCallback
    private void onCoverPicked(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != android.app.Activity.RESULT_OK || result.getData() == null) {
            call.reject("未选择封面图片"); return;
        }
        Uri uri = result.getData().getData();
        if (uri == null) { call.reject("无法读取图片"); return; }
        String id = call.getString("id", "");
        try {
            JSONObject lib = readLibrary();
            JSONArray tracks = lib.optJSONArray("tracks");
            for (int i = 0; i < (tracks == null ? 0 : tracks.length()); i++) {
                JSONObject t = tracks.optJSONObject(i);
                if (t != null && String.valueOf(t.opt("id")).equals(id)) {
                    File folder = trackFolder(t);
                    File cover = new File(folder, "cover-cut.png");
                    copyUri(uri, cover);
                    String dirName = folder.getParentFile() != null ? folder.getParentFile().getName() : DEFAULT_DIR;
                    String relBase = dirName + File.separator + folder.getName() + File.separator;
                    t.put("cover", relBase + "cover-cut.png");
                    tracks.put(i, t);
                    lib.put("tracks", tracks);
                    writeLibrary(lib);
                    call.resolve(enrich(t));
                    return;
                }
            }
            call.reject("曲目不存在");
        } catch (Exception e) {
            call.reject("挂载封面失败: " + e.getMessage());
        }
    }

    @PluginMethod
    public void pickLrc(PluginCall call) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        intent.addCategory(Intent.CATEGORY_OPENABLE);
        intent.setType("*/*");
        // LRC 常被系统识别成 text/plain 或 application/octet-stream，多给几种类型避免选不到
        intent.putExtra(Intent.EXTRA_MIME_TYPES, new String[]{
                "text/plain", "text/*", "application/octet-stream", "application/x-subrip"});
        startActivityForResult(call, intent, "onLrcPicked");
    }

    @ActivityCallback
    private void onLrcPicked(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != android.app.Activity.RESULT_OK || result.getData() == null) {
            call.reject("未选择歌词文件"); return;
        }
        Uri uri = result.getData().getData();
        if (uri == null) { call.reject("无法读取歌词"); return; }
        String id = call.getString("id", "");
        try {
            JSONObject lib = readLibrary();
            JSONArray tracks = lib.optJSONArray("tracks");
            for (int i = 0; i < (tracks == null ? 0 : tracks.length()); i++) {
                JSONObject t = tracks.optJSONObject(i);
                if (t != null && String.valueOf(t.opt("id")).equals(id)) {
                    File folder = trackFolder(t);
                    File lrc = new File(folder, "lyrics.lrc");
                    copyUri(uri, lrc);
                    String dirName = folder.getParentFile() != null ? folder.getParentFile().getName() : DEFAULT_DIR;
                    String relBase = dirName + File.separator + folder.getName() + File.separator;
                    t.put("lyric", relBase + "lyrics.lrc");
                    tracks.put(i, t);
                    lib.put("tracks", tracks);
                    writeLibrary(lib);
                    call.resolve(enrich(t));
                    return;
                }
            }
            call.reject("曲目不存在");
        } catch (Exception e) {
            call.reject("挂载歌词失败: " + e.getMessage());
        }
    }

    @PluginMethod
    public void pickFolder(PluginCall call) {
        Intent intent = new Intent(Intent.ACTION_OPEN_DOCUMENT_TREE);
        startActivityForResult(call, intent, "onFolderPicked");
    }

    @ActivityCallback
    private void onFolderPicked(PluginCall call, ActivityResult result) {
        if (call == null) return;
        if (result.getResultCode() != android.app.Activity.RESULT_OK || result.getData() == null) {
            call.reject("未选择文件夹"); return;
        }
        Uri tree = result.getData().getData();
        if (tree == null) { call.reject("无法读取所选文件夹"); return; }
        importFolder(tree, call);
    }

    // ---- 整文件夹批量导入 ----

    private static final Set<String> AUDIO_EXT = new HashSet<>(Arrays.asList(
            "mp3", "flac", "wav", "m4a", "ogg", "aac", "opus", "ape", "wma"));
    private static final Set<String> IMAGE_EXT = new HashSet<>(Arrays.asList(
            "png", "jpg", "jpeg", "webp"));

    private void importFolder(Uri tree, PluginCall call) {
        try {
            DocumentFile root = DocumentFile.fromTreeUri(getContext(), tree);
            if (root == null) { call.reject("无法读取所选文件夹"); return; }

            JSONObject lib = readLibrary();
            JSONArray tracks = lib.optJSONArray("tracks");
            if (tracks == null) { tracks = new JSONArray(); lib.put("tracks", tracks); }

            long nextId = 1;
            for (int i = 0; i < tracks.length(); i++) {
                JSONObject t = tracks.optJSONObject(i);
                if (t != null) nextId = Math.max(nextId, t.optLong("id", 0) + 1);
            }

            File baseDir = curDir(readIndex());
            String dirName = baseDir.getName();
            List<JSONObject> imported = new ArrayList<>();
            for (DocumentFile dir : root.listFiles()) {
                if (dir == null || !dir.isDirectory()) continue;
                DocumentFile audio = findByExt(dir, AUDIO_EXT);
                if (audio == null) continue;

                DocumentFile cover = findByName(dir, "cover-cut.png");
                if (cover == null) cover = findByExt(dir, IMAGE_EXT);
                DocumentFile lrc = findByExt(dir, java.util.Collections.singleton("lrc"));

                String folderName = sanitize(dir.getName());
                if (folderName.isEmpty()) folderName = "曲目";
                File folder = new File(baseDir, folderName);
                if (!folder.exists()) folder.mkdirs();

                String audioName = folderName + "." + extension(audio.getName());
                File audioFile = new File(folder, audioName);
                copyUri(audio.getUri(), audioFile);

                String[] meta = readMeta(audio.getUri());
                String title = sanitize(meta[0]);
                String artist = sanitize(meta[1]);
                long duration = meta[2].isEmpty() ? 0 : Long.parseLong(meta[2]);
                if (title.isEmpty()) title = sanitize(baseName(audio.getName()));
                if (artist.isEmpty()) artist = "未知艺术家";

                String coverRel = "", lrcRel = "";
                if (cover != null) {
                    File cf = new File(folder, "cover-cut.png");
                    copyUri(cover.getUri(), cf);
                    coverRel = dirName + File.separator + folderName + File.separator + "cover-cut.png";
                }
                if (lrc != null) {
                    File lf = new File(folder, "lyrics.lrc");
                    copyUri(lrc.getUri(), lf);
                    lrcRel = dirName + File.separator + folderName + File.separator + "lyrics.lrc";
                }

                JSONObject track = new JSONObject();
                track.put("id", nextId++);
                track.put("title", title);
                track.put("artist", artist);
                track.put("duration", duration);
                track.put("src", dirName + File.separator + folderName + File.separator + audioName);
                track.put("cover", coverRel);
                track.put("lyric", lrcRel);
                tracks.put(track);
                imported.add(enrich(track));
            }

            writeLibrary(lib);

            JSObject res = new JSObject();
            res.put("imported", imported.size());
            JSArray arr = new JSArray();
            for (JSONObject t : imported) arr.put(t);
            res.put("tracks", arr);
            call.resolve(res);
        } catch (Exception e) {
            call.reject("批量导入失败: " + e.getMessage());
        }
    }

    private DocumentFile findByExt(DocumentFile dir, Set<String> exts) {
        if (dir == null || !dir.isDirectory()) return null;
        for (DocumentFile f : dir.listFiles()) {
            if (f == null || !f.isFile()) continue;
            String n = f.getName() == null ? "" : f.getName().toLowerCase();
            for (String e : exts) if (n.endsWith("." + e)) return f;
        }
        return null;
    }

    private DocumentFile findByName(DocumentFile dir, String name) {
        if (dir == null || !dir.isDirectory()) return null;
        for (DocumentFile f : dir.listFiles()) {
            if (f != null && f.isFile() && name.equalsIgnoreCase(f.getName())) return f;
        }
        return null;
    }

    private String baseName(String name) {
        if (name == null) return "";
        int dot = name.lastIndexOf('.');
        return dot > 0 ? name.substring(0, dot) : name;
    }

    // ---- 工具 ----

    private JSObject enrich(JSONObject t) throws Exception {
        JSObject o = new JSObject();
        o.put("id", t.optLong("id", 0));
        o.put("title", t.optString("title", "未知曲目"));
        o.put("artist", t.optString("artist", ""));
        o.put("duration", t.optLong("duration", 0));
        o.put("src", t.optString("src", ""));
        o.put("cover", t.optString("cover", ""));
        o.put("lyric", t.optString("lyric", ""));
        o.put("coverData", readCoverData(t.optString("cover", "")));
        o.put("lyricText", readLrcText(t.optString("lyric", "")));
        return o;
    }

    private String readCoverData(String rel) {
        if (!fileExists(rel)) return "";
        try {
            byte[] bytes = readBytes(new File(filesDir(), rel));
            String ext = extension(rel);
            String mime = "jpg".equals(ext) || "jpeg".equals(ext) ? "image/jpeg"
                    : ("png".equals(ext) ? "image/png" : "image/webp");
            return "data:" + mime + ";base64," + Base64.encodeToString(bytes, Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    private String readLrcText(String rel) {
        if (!fileExists(rel)) return "";
        try {
            return decodeText(readBytes(new File(filesDir(), rel)));
        } catch (Exception e) {
            return "";
        }
    }

    // 先按严格 UTF-8 解码，遇到非法字节再按 GBK（国内 LRC 常见编码），避免中文歌词变乱码
    private String decodeText(byte[] bytes) {
        try {
            java.nio.charset.CharsetDecoder dec = java.nio.charset.StandardCharsets.UTF_8.newDecoder();
            dec.onMalformedInput(java.nio.charset.CodingErrorAction.REPORT);
            dec.onUnmappableCharacter(java.nio.charset.CodingErrorAction.REPORT);
            String s = dec.decode(java.nio.ByteBuffer.wrap(bytes)).toString();
            return s.startsWith("\uFEFF") ? s.substring(1) : s;
        } catch (Exception e) {
            try {
                return new String(bytes, "GBK");
            } catch (Exception e2) {
                return new String(bytes);
            }
        }
    }

    private byte[] readBytes(File f) throws Exception {
        FileInputStream in = new FileInputStream(f);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        in.close();
        return out.toByteArray();
    }

    private File trackFolder(JSONObject t) {
        String src = t.optString("src", "");
        if (!src.isEmpty()) {
            File f = new File(filesDir(), src);
            return f.getParentFile() != null ? f.getParentFile() : curDir(readIndex());
        }
        return curDir(readIndex());
    }

    private void deleteTrackFolder(JSONObject t) {
        File folder = trackFolder(t);
        if (folder != null && folder.exists()) {
            File[] fs = folder.listFiles();
            if (fs != null) for (File f : fs) f.delete();
            folder.delete();
        }
    }

    private boolean fileExists(String rel) {
        if (rel == null || rel.isEmpty()) return false;
        return new File(filesDir(), rel).exists();
    }

    private long fileSize(String rel) {
        if (!fileExists(rel)) return 0;
        return new File(filesDir(), rel).length();
    }

    private void copyUri(Uri uri, File dst) throws Exception {
        InputStream in = getContext().getContentResolver().openInputStream(uri);
        if (in == null) throw new Exception("无法打开文件流");
        FileOutputStream out = new FileOutputStream(dst);
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
        out.flush();
        out.close();
        in.close();
    }

    private String[] readMeta(Uri uri) {
        String title = "", artist = "", duration = "";
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(getContext(), uri);
            title = nz(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_TITLE));
            artist = nz(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_ARTIST));
            duration = nz(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
        } catch (Exception ignored) {
        } finally {
            try { mmr.release(); } catch (Exception ignored) {}
        }
        return new String[]{title, artist, duration};
    }

    private long readDuration(File audio) {
        MediaMetadataRetriever mmr = new MediaMetadataRetriever();
        try {
            mmr.setDataSource(audio.getAbsolutePath());
            String d = nz(mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION));
            return d.isEmpty() ? 0 : Long.parseLong(d);
        } catch (Exception e) {
            return 0;
        } finally {
            try { mmr.release(); } catch (Exception ignored) {}
        }
    }

    private String displayName(Uri uri) {
        String name = "";
        try (android.database.Cursor c = getContext().getContentResolver().query(uri, null, null, null, null)) {
            if (c != null && c.moveToFirst()) {
                int idx = c.getColumnIndex(android.provider.OpenableColumns.DISPLAY_NAME);
                if (idx >= 0) name = c.getString(idx);
            }
        } catch (Exception ignored) {}
        return name == null ? "" : name;
    }

    private String extension(String name) {
        if (name == null || !name.contains(".")) return "";
        return name.substring(name.lastIndexOf('.') + 1).toLowerCase();
    }

    private String sanitize(String s) {
        if (s == null) return "";
        return s.replaceAll("[\\\\/:*?\"<>|]", " ").trim();
    }

    private String nz(String s) { return s == null ? "" : s; }

    // ---- JSON 工具 ----

    private JSONObject readJsonFile(File f) throws Exception {
        byte[] buf = new byte[(int) f.length()];
        FileInputStream in = new FileInputStream(f);
        int r = in.read(buf);
        in.close();
        return new JSONObject(new String(buf, 0, Math.max(r, 0), "UTF-8"));
    }

    /**
     * 原子写入：先落临时文件并刷盘，再改名替换正式文件；避免覆盖写中途崩溃导致索引损坏、空库。
     */
    private void writeJsonFile(File f, JSONObject o) throws Exception {
        File parent = f.getParentFile() != null ? f.getParentFile() : filesDir();
        if (!parent.exists()) parent.mkdirs();
        File tmp = new File(parent, f.getName() + ".tmp");
        FileOutputStream out = new FileOutputStream(tmp);
        out.write(o.toString(2).getBytes("UTF-8"));
        out.flush();
        out.getFD().sync();
        out.close();
        try {
            java.nio.file.Files.move(tmp.toPath(), f.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                    java.nio.file.StandardCopyOption.ATOMIC_MOVE);
        } catch (Exception atomicFail) {
            // 个别文件系统不支持原子移动，退化为替换复制并清理临时文件
            java.nio.file.Files.copy(tmp.toPath(), f.toPath(),
                    java.nio.file.StandardCopyOption.REPLACE_EXISTING);
            if (tmp.exists()) tmp.delete();
        }
    }
}
