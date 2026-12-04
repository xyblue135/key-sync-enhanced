package com.devoid.keysync.data.local

import android.content.Context
import android.util.Log
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.floatPreferencesKey
import androidx.datastore.preferences.core.intPreferencesKey
import androidx.datastore.preferences.core.stringPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import com.devoid.keysync.model.AppConfig
import com.devoid.keysync.model.DraggableItem
import com.devoid.keysync.model.Profile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json

/**
 * Outcome of reading the persisted profile blob.
 *
 * The three cases must stay distinguishable. Collapsing "the store could not be
 * read" and "nothing was ever stored" into one empty list is what let a single
 * corrupt byte wipe every profile: the caller took the first-run branch and
 * overwrote the blob with freshly migrated defaults.
 */
sealed interface ProfilesLoad {
    /** Nothing has ever been persisted. Bootstrapping defaults is safe. */
    data object Absent : ProfilesLoad

    /** The blob decoded successfully. */
    data class Loaded(val profiles: List<Profile>) : ProfilesLoad

    /**
     * A blob exists but could not be decoded, or the store itself could not be
     * read. [raw] keeps the original text when it was available so the caller
     * can preserve it rather than overwrite it.
     */
    data class Unreadable(val raw: String?, val cause: Throwable) : ProfilesLoad
}

private const val TAG = "DataStoreManager"

/** Preserve corrupt files. Read failures are reported below, never replaced with an empty store. */
val Context.datastore by preferencesDataStore(name = "app_configurations")

class DataStoreManager internal constructor(
    private val store: DataStore<Preferences>,
    private val reportError: (String, Throwable) -> Unit = { message, error -> Log.e(TAG, message, error); Unit },
) {
    constructor(context: Context) : this(context.datastore)

    // Closed until the original profile blob has been read successfully. A failed
    // read must also prevent later UI edits/service shutdown from overwriting it.
    @Volatile
    var canWriteProfiles: Boolean = false
        private set

    private fun requireWritableProfiles() {
        check(canWriteProfiles) { "预设尚未成功读取，本次修改不会保存，请重启后重试" }
    }

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
        coerceInputValues = true
        encodeDefaults = true
    }

    companion object {
        fun getButtonsConfigKey(packageName: String): Preferences.Key<String> =
            stringPreferencesKey("buttons_config_$packageName")

        val ADDED_PACKAGES = stringPreferencesKey("added_packages")
        val POINTER_SENSITIVITY = floatPreferencesKey("pointer_sensitivity")
        val OVERLAY_OPACITY = floatPreferencesKey("overlay_opacity")

        /**
         * 播放态隐藏悬浮层：把窗口 alpha 置 0。
         *
         * 实测（Redmi M098FE）：全屏悬浮窗存在时，下层窗口收到的每个触摸事件都带
         * `FLAG_WINDOW_IS_OBSCURED`（`obs=true`）；窗口未运行时同一个面板是 `obs=false`。
         * 这是游戏能直接读到的"屏幕上有别的应用"证据。
         *
         * 窗口的 `touchOcclusionMode` 是 USE_OPACITY，alpha 归零后不再计入遮挡；
         * 窗口仍然是 `NOT_TOUCHABLE`（触摸穿透）且可获焦点（收键盘/鼠标），
         * 所以功能不变，只是不可见。
         */
        val HIDE_OVERLAY_IN_PLAY = booleanPreferencesKey("hide_overlay_in_play")

        /**
         * 播放态"输入接收窗"的停靠角与尺寸。
         *
         * 实测：只要窗口可见且与触摸点重叠，该触摸就会被标 FLAG_WINDOW_IS_OBSCURED。
         * 播放态把窗口缩成一小块放在用户确认不会触碰的区域，就能把被标记的触摸
         * 面积从"整屏"压到"那一小块"。窗口仍需可见（alpha>0），否则会变成
         * NOT_VISIBLE 并失去输入派发能力（实测 ANR）。
         *
         * 角：0=左上 1=右上 2=左下 3=右下。
         */
        val OVERLAY_SINK_CORNER = intPreferencesKey("overlay_sink_corner")
        val OVERLAY_SINK_WIDTH_DP = intPreferencesKey("overlay_sink_width_dp")
        val OVERLAY_SINK_HEIGHT_DP = intPreferencesKey("overlay_sink_height_dp")

        /**
         * 内核级注入（uinput）开关。
         *
         * 开启后会在系统里创建一个**真实输入设备**并由它发触摸：deviceId 真实分配、
         * 时间戳由内核打、系统侧无注入记录。不需要 root，但依赖 Shizuku 已授权。
         * 失败会退回 injectInputEvent。
         */
        val UINPUT_ENABLED = booleanPreferencesKey("uinput_enabled")

        /**
         * 禁止自动回退：内核注入已请求但设备没建起来时，直接丢弃事件，
         * 不退回 injectInputEvent（那条路径的 deviceId 不是真实设备）。
         * 默认开启；关闭后恢复旧的“失败自动回退”行为。
         */
        val UINPUT_NO_FALLBACK = booleanPreferencesKey("uinput_no_fallback")
        /** 光标渲染刷新率（Hz），默认 60；只影响显示，不影响鼠标逻辑。 */
        val CURSOR_RENDER_HZ = intPreferencesKey("cursor_render_hz")

        /**
         * 悬浮窗顶部状态提示条（预设名 · 模式 · 最近输入）的显隐。
         * 全局键：提示条是纯信息展示，关掉它通常是想一直关着，
         * 因此与 keysVisible 不同，这个开关会被持久化。
         */
        val STATUS_BAR_VISIBLE = booleanPreferencesKey("status_bar_visible")

        // 按键拟人化（随机偏移）开关与强度：全局键，对所有预设统一生效。
        val WASD_HUMANIZATION = booleanPreferencesKey("wasd_humanization")
        val KEY_HUMANIZATION = booleanPreferencesKey("key_humanization")
        val HUMANIZATION_STRENGTH = floatPreferencesKey("humanization_strength")
        /** 偏移强度 1–100（新刻度）；旧 float 键仅用于迁移。 */
        val HUMANIZATION_STRENGTH_SCALE = intPreferencesKey("humanization_strength_scale")
        /** WASD 方向晃动幅度 1–100（独立于整体强度）。 */
        val WASD_SWAY = intPreferencesKey("wasd_sway")
        /** 注入采样率（Hz）。0 = 跟随当前显示刷新率。 */
        val INPUT_REPORT_HZ = intPreferencesKey("input_report_hz")

        /** 按键遮罩形状：true = 圆形（默认），false = 方形。 */
        val KEY_SHAPE_ROUND = booleanPreferencesKey("key_shape_round")

        val BLOCK_WASD_IN_CURSOR = booleanPreferencesKey("block_wasd_in_cursor")
        // 每方向偏移系数（百分比，0–200）。100 = 与全局「方向晃动」一致。
        val WASD_SWAY_W = intPreferencesKey("wasd_sway_w")
        val WASD_SWAY_A = intPreferencesKey("wasd_sway_a")
        val WASD_SWAY_S = intPreferencesKey("wasd_sway_s")
        val WASD_SWAY_D = intPreferencesKey("wasd_sway_d")
        val WASD_SWAY_DIAGONAL = intPreferencesKey("wasd_sway_diagonal")
        /** 过渡段极小毛刺幅度，按 0.1px 存整数（默认 4 = 0.4px）。 */
        val WASD_TRANSIT_TREMOR = intPreferencesKey("wasd_transit_tremor_tenth_px")
        /** 到位驻留抖动幅度，按 0.1px 存整数（默认 8 = 0.8px）。 */
        val WASD_HOLD_TREMOR = intPreferencesKey("wasd_hold_tremor_tenth_px")
        /** 到位后静默多久再开始驻留抖动（ms）。 */
        val WASD_HOLD_SETTLE_MS = intPreferencesKey("wasd_hold_settle_ms")
        /** WASD 回中落点的随机圆半径（px）。 */
        val WASD_CENTER_JITTER_PX = intPreferencesKey("wasd_center_jitter_px")
        /** 鼠标回中节流（ms，0–120）。 */
        val AIM_RECENTER_INTERVAL_MS = intPreferencesKey("aim_recenter_interval_ms")
        /** 开火时视角使用整屏自由行程（不套用鼠标活动范围）。 */
        val FIRE_FREE_AIM = booleanPreferencesKey("fire_free_aim")
        /** 随机偏移间隔（ms），默认 1000；全局键，与拟人化开关一起生效。 */
        val HUMANIZATION_INTERVAL_MS = intPreferencesKey("humanization_interval_ms")
        /** WASD 换向时是否沿圆弧过渡，默认开启。 */
        val WASD_TRANSITION = booleanPreferencesKey("wasd_transition")
        /** WASD 换向过渡时长（ms），默认 80。 */
        val WASD_TRANSITION_MS = intPreferencesKey("wasd_transition_ms")
        /** WASD 抖动间隔是否使用自定义随机区间，默认开启。 */
        val WASD_JITTER_RANDOM_ENABLED = booleanPreferencesKey("wasd_jitter_random_enabled")
        /** WASD 随机抖动间隔下限（ms），默认 200。 */
        val WASD_JITTER_MIN_MS = intPreferencesKey("wasd_jitter_min_ms")
        /** WASD 随机抖动间隔上限（ms），默认 300。 */
        val WASD_JITTER_MAX_MS = intPreferencesKey("wasd_jitter_max_ms")
        /** Alt+D 拖拽丢弃开关（全局），默认关闭，避免误触。 */
        val DISCARD_DRAG_ENABLED = booleanPreferencesKey("discard_drag_enabled")
        /** Alt+D 拖拽速度倍数（1–10，默认 5 = 原速的 5 倍）。 */
        val DISCARD_DRAG_SPEED = floatPreferencesKey("discard_drag_speed")
        /** 默认拖拽速度降速一半的一次性迁移标记。 */
        val DISCARD_SPEED_HALVED = booleanPreferencesKey("discard_speed_halved")
        /** Alt+D 拖拽开始前先按住鼠标的时长（ms），默认 200。 */
        val DISCARD_PRESS_HOLD_MS = intPreferencesKey("discard_press_hold_ms")
        /** F 光标滚轮操控（全局），默认开启。 */
        val F_SCROLL_CONTROL_ENABLED = booleanPreferencesKey("f_scroll_control_enabled")
        /** 每格滚轮短滑的像素距离，默认 120。 */
        val F_SCROLL_SWIPE_PX = floatPreferencesKey("f_scroll_swipe_px")
        /** 滚轮方向反转（默认关闭：滚轮向下 = 手指向下滑）。 */
        val F_SCROLL_INVERT = booleanPreferencesKey("f_scroll_invert")
        /** F 光标滚轮操控：每小步延迟（ms），默认 7。 */
        val F_SCROLL_STEP_DELAY_MS = intPreferencesKey("f_scroll_step_delay_ms")
        /** F 滚轮操控：触发「向上滑」的物理键，默认鼠标滚轮向上。 */
        val F_SCROLL_UP_KEY_CODE = intPreferencesKey("f_scroll_up_key_code")
        /** F 滚轮操控：触发「向下滑」的物理键，默认鼠标滚轮向下。 */
        val F_SCROLL_DOWN_KEY_CODE = intPreferencesKey("f_scroll_down_key_code")
        /** 玩法模式定义（简易 + 高级 A/B）的 JSON。 */
        val PLAY_MODES = stringPreferencesKey("play_modes")
        /** 当前玩法模式下标：0 = 简易，1 = 高级 A，2 = 高级 B。 */
        val CURRENT_PLAY_MODE = intPreferencesKey("current_play_mode")
        /** M 键开关地图并切换鼠标（全局），默认开启。 */
        val MAP_MOUSE_TOGGLE_ENABLED = booleanPreferencesKey("map_mouse_toggle_enabled")
        /** F 交互后左键唤出光标（全局），默认开启。 */
        val F_CURSOR_CLICK_ENABLED = booleanPreferencesKey("f_cursor_click_enabled")
        /** 物理 ESC / Tab 关闭界面后自动回射击模式（全局），默认开启。 */
        val TAB_ESC_AIM_ENABLED = booleanPreferencesKey("tab_esc_aim_enabled")
        /** 回瞄准延迟（ms），默认 110。 */
        val TAB_ESC_AIM_DELAY_MS = intPreferencesKey("tab_esc_aim_delay_ms")
        /** ESC 按下后批量点击落点（全局），默认关闭。 */
        val ESC_AFTER_TAP_ENABLED = booleanPreferencesKey("esc_after_tap_enabled")
        /** ESC 后首次点击的延迟（ms），默认 100。 */
        val ESC_AFTER_TAP_DELAY_MS = intPreferencesKey("esc_after_tap_delay_ms")
        /** ESC 后多个落点之间的间隔（ms），默认 50。 */
        val ESC_AFTER_TAP_INTERVAL_MS = intPreferencesKey("esc_after_tap_interval_ms")
        /** F 交互后允许左键唤出光标的窗口（ms），默认 1000。 */
        val F_CURSOR_CLICK_WINDOW_MS = intPreferencesKey("f_cursor_click_window_ms")
        /** 快速近战默认键已从 V 迁移到右侧小键盘 num0 的一次性标记。 */
        val QUICK_MELEE_NUMPAD_MIGRATED = booleanPreferencesKey("quick_melee_numpad_migrated")
        /** 快速近战触发键已从 Alt+5 迁移到 Alt+0 的一次性标记。 */
        val QUICK_MELEE_TRIGGER_ZERO_MIGRATED = booleanPreferencesKey("quick_melee_trigger_zero_migrated")
        /** 快速近战宏默认改为关闭的一次性迁移标记。 */
        val QUICK_MELEE_DEFAULT_OFF = booleanPreferencesKey("quick_melee_default_off")

        /* -------- 鼠标高级参数（全局，与预设无关） -------- */
        /** 单帧位移断点阈值（px），默认 240。 */
        val MOUSE_JUMP_THRESHOLD_PX = intPreferencesKey("mouse_jump_threshold_px")
        /** 是否在一段手势内锁存相对轴/绝对坐标解析方式，默认开启。 */
        val MOUSE_MODE_LATCH = booleanPreferencesKey("mouse_mode_latch")
        /** 是否缓存屏幕尺寸，默认开启。 */
        val SCREEN_SIZE_CACHE = booleanPreferencesKey("screen_size_cache")
        /** 「防止大幅甩动导致视角问题」总开关，关闭后断点过滤 / 输入锁存 / 屏幕尺寸缓存都不生效。 */
        val MOUSE_GUARD_ENABLED = booleanPreferencesKey("mouse_guard_enabled")

        /* -------- 鼠标双范围（全局）：位置相对 ` 按钮，跟随主按钮移动 -------- */
        val MOUSE_AREA_OFFSET_X = floatPreferencesKey("mouse_area_offset_x")
        val MOUSE_AREA_OFFSET_Y = floatPreferencesKey("mouse_area_offset_y")
        val MOUSE_AREA_HALF = floatPreferencesKey("mouse_area_half")
        val LANDING_AREA_OFFSET_X = floatPreferencesKey("landing_area_offset_x")
        val LANDING_AREA_OFFSET_Y = floatPreferencesKey("landing_area_offset_y")
        val LANDING_AREA_HALF = floatPreferencesKey("landing_area_half")
        /** 射击模式空闲多久后下次移动重新落指（ms），0 = 关闭，默认 1000。 */
        val AIM_IDLE_REANCHOR_MS = intPreferencesKey("aim_idle_reanchor_ms")
        /** 瞄准回中预设（[com.devoid.keysync.domain.AimRecenterMode] 的 name）。 */
        val AIM_RECENTER_MODE = stringPreferencesKey("aim_recenter_mode")

        val KEYS_CONFIG = stringPreferencesKey("keys_config")

        /** All user-defined keymap presets. */
        val PROFILES = stringPreferencesKey("profiles")

        /** ID of the currently-active profile. */
        val ACTIVE_PROFILE_ID = stringPreferencesKey("active_profile_id")

        /**
         * A backup of an unreadable [PROFILES] blob. The active blob is also
         * preserved; an older, different backup must never be overwritten.
         */
        val PROFILES_QUARANTINE = stringPreferencesKey("profiles_quarantine")
    }

    /**
     * DataStore surfaces I/O failures (unreadable file, no space, revoked
     * storage) as exceptions on the `data` flow. A fallback completes this
     * collection without a crash; it does not retry or keep the upstream alive.
     * Profile reads use an explicit Unreadable result instead of defaults.
     */
    private fun <T> Flow<T>.recoverFromReadFailure(fallback: T, label: String): Flow<T> =
        catch { t ->
            if (t is CancellationException) throw t
            reportError("DataStore read failed for $label; falling back to default", t)
            emit(fallback)
        }

    fun getButtonsConfigKeys(): Flow<List<Preferences.Key<String>>> {
        return store.data
            .map { pref ->
                pref.asMap().keys
                    .filter { it.name.startsWith("buttons_config") }
                    // Rebuild the key from its name rather than casting it. The
                    // type argument is erased, so `as Preferences.Key<String>` is
                    // an unchecked cast that cannot fail loudly; every
                    // buttons_config_* key is written as a String key anyway.
                    .map { stringPreferencesKey(it.name) }
            }
            .recoverFromReadFailure(emptyList(), "buttons_config keys")
    }

    suspend fun <T> remove(key: Preferences.Key<T>) {
        store.edit { pref ->
            pref.remove(key)
        }
    }

    suspend fun save(key: Preferences.Key<String>, value: List<DraggableItem>) {
        val json = json.encodeToString(value)
        store.edit { pref ->
            pref[key] = json
        }
    }

    fun getButtons(key: Preferences.Key<String>): Flow<List<DraggableItem>> {
        return store.data
            .map { pref ->
                val raw = pref[key] ?: return@map emptyList()
                try {
                    json.decodeFromString<List<DraggableItem>>(raw)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    reportError("invalid button mapping JSON for '${key.name}'", t)
                    emptyList()
                }
            }
            .recoverFromReadFailure(emptyList(), "button mapping '${key.name}'")
    }

    suspend fun saveList(key: Preferences.Key<String>, value: List<String>) {
        val json = json.encodeToString(value)
        store.edit { pref ->
            pref[key] = json
        }
    }

    fun getList(key: Preferences.Key<String>): Flow<List<String>> {
        return store.data
            .map { pref ->
                val raw = pref[key] ?: return@map emptyList()
                try {
                    json.decodeFromString<List<String>>(raw)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    reportError("invalid JSON list for '${key.name}'", t)
                    emptyList()
                }
            }
            .recoverFromReadFailure(emptyList(), "list '${key.name}'")
    }

    suspend fun save(key: Preferences.Key<String>, value: AppConfig) {
        val json = json.encodeToString(value)
        store.edit { pref ->
            pref[key] = json
        }
    }

    fun getKeyConfig(key: Preferences.Key<String>): Flow<AppConfig> {
        return store.data
            .map { pref ->
                val raw = pref[key] ?: return@map AppConfig.Default
                try {
                    json.decodeFromString<AppConfig>(raw)
                } catch (t: Throwable) {
                    if (t is CancellationException) throw t
                    reportError("invalid AppConfig JSON for '${key.name}'; using defaults", t)
                    AppConfig.Default
                }
            }
            .recoverFromReadFailure(AppConfig.Default, "AppConfig '${key.name}'")
    }

    /* ---------- profile storage ---------- */

    suspend fun saveProfiles(profiles: List<Profile>) {
        requireWritableProfiles()
        val raw = json.encodeToString(profiles)
        store.edit { pref ->
            requireWritableProfiles()
            pref[PROFILES] = raw
        }
    }

    /**
     * Reads the profile blob without collapsing failures into "empty".
     *
     * Callers must branch on [ProfilesLoad]: only [ProfilesLoad.Absent] may be
     * treated as a first run. Overwriting on [ProfilesLoad.Unreadable] destroys
     * the user's layouts.
     */
    fun getProfilesLoad(): Flow<ProfilesLoad> {
        return store.data
            .map { pref ->
                decodeProfiles(pref[PROFILES]).also { canWriteProfiles = it !is ProfilesLoad.Unreadable }
            }
            .catch { t ->
                if (t is CancellationException) throw t
                canWriteProfiles = false
                reportError("DataStore read failed while loading profiles", t)
                emit(ProfilesLoad.Unreadable(null, t))
            }
    }

    private fun decodeProfiles(raw: String?): ProfilesLoad {
        if (raw == null) return ProfilesLoad.Absent
        return try {
            ProfilesLoad.Loaded(json.decodeFromString(raw))
        } catch (t: Throwable) {
            if (t is CancellationException) throw t
            reportError("profile blob is present but not decodable; preserving it", t)
            ProfilesLoad.Unreadable(raw, t)
        }
    }

    /**
     * Copies an unreadable blob aside without replacing the active blob.
     *
     * Kept under a separate key rather than in a file so it rides along with the
     * rest of the preferences and can be recovered by a later build that fixes
     * the decoder.
     */
    suspend fun quarantineUnreadableProfiles(raw: String) {
        store.edit { pref ->
            check(pref[PROFILES] == raw) { "Profile data changed before backup" }
            val previous = pref[PROFILES_QUARANTINE]
            check(previous == null || previous == raw) { "An earlier profile backup already exists" }
            pref[PROFILES_QUARANTINE] = raw
        }
    }

    fun getQuarantinedProfiles(): Flow<String?> {
        return store.data
            .map { pref -> pref[PROFILES_QUARANTINE] }
            .recoverFromReadFailure(null, "quarantined profiles")
    }

    suspend fun saveActiveProfileId(id: String?) {
        requireWritableProfiles()
        store.edit { pref ->
            requireWritableProfiles()
            if (id == null) pref.remove(ACTIVE_PROFILE_ID) else pref[ACTIVE_PROFILE_ID] = id
        }
    }

    fun getActiveProfileId(): Flow<String?> {
        return store.data
            .map { pref -> pref[ACTIVE_PROFILE_ID] }
            .recoverFromReadFailure(null, "active profile id")
    }

    suspend fun save(key: Preferences.Key<String>, value: String) {
        store.edit { pref ->
            pref[key] = value
        }
    }


    fun getString(key: Preferences.Key<String>): Flow<String?> {
        return store.data
            .map { pref -> pref[key] }
            .recoverFromReadFailure(null, "string '${key.name}'")
    }

    suspend fun save(key: Preferences.Key<Int>, value: Int) {
        store.edit { pref ->
            pref[key] = value
        }
    }

    fun getInt(key: Preferences.Key<Int>): Flow<Int?> {
        return store.data
            .map { pref -> pref[key] }
            .recoverFromReadFailure(null, "int '${key.name}'")
    }

    suspend fun save(key: Preferences.Key<Float>, value: Float) {
        store.edit { pref ->
            pref[key] = value
        }
    }

    fun getFloat(key: Preferences.Key<Float>): Flow<Float?> {
        return store.data
            .map { pref -> pref[key] }
            .recoverFromReadFailure(null, "float '${key.name}'")
    }

    suspend fun save(key: Preferences.Key<Boolean>, value: Boolean) {
        store.edit { pref ->
            pref[key] = value
        }
    }

    fun getBoolean(key: Preferences.Key<Boolean>): Flow<Boolean?> {
        return store.data
            .map { pref -> pref[key] }
            .recoverFromReadFailure(null, "boolean '${key.name}'")
    }


}