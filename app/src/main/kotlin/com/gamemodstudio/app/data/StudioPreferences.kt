package com.gamemodstudio.app.data

import android.content.Context
import com.gamemodstudio.app.BuildConfig
import com.gamemodstudio.feature.translator.AiProviderType
import com.gamemodstudio.feature.translator.AiTranslationConfig

class StudioPreferences(context: Context) {
    private val prefs = context.getSharedPreferences("gamemodstudio_prefs", Context.MODE_PRIVATE)

    var aiProvider: AiProviderType
        get() = AiProviderType.fromStored(prefs.getString(KEY_AI_PROVIDER, AiProviderType.DEEPSEEK.name))
        set(value) = prefs.edit().putString(KEY_AI_PROVIDER, value.name).apply()

    var deepseekApiKey: String
        get() = prefs.getString(KEY_DEEPSEEK_API_KEY, "").orEmpty().ifBlank {
            BuildConfig.DEFAULT_DEEPSEEK_API_KEY
        }
        set(value) = prefs.edit().putString(KEY_DEEPSEEK_API_KEY, value.trim()).apply()

    var deepseekBaseUrl: String
        get() = prefs.getString(KEY_DEEPSEEK_BASE_URL, null).orEmpty()
            .ifBlank { BuildConfig.DEFAULT_DEEPSEEK_BASE_URL }
            .ifBlank { AiProviderType.DEEPSEEK.defaultBaseUrl }
        set(value) = prefs.edit().putString(
            KEY_DEEPSEEK_BASE_URL,
            value.trim().ifBlank { AiProviderType.DEEPSEEK.defaultBaseUrl }
        ).apply()

    var deepseekModel: String
        get() = prefs.getString(KEY_DEEPSEEK_MODEL, null).orEmpty()
            .ifBlank { BuildConfig.DEFAULT_DEEPSEEK_MODEL }
            .ifBlank { AiProviderType.DEEPSEEK.defaultModel }
        set(value) = prefs.edit().putString(
            KEY_DEEPSEEK_MODEL,
            value.trim().ifBlank { AiProviderType.DEEPSEEK.defaultModel }
        ).apply()

    var geminiApiKey: String
        get() = prefs.getString(KEY_GEMINI_API_KEY, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_GEMINI_API_KEY, value.trim()).apply()

    var customOpenAiApiKey: String
        get() = prefs.getString(KEY_CUSTOM_OPENAI_API_KEY, "").orEmpty()
        set(value) = prefs.edit().putString(KEY_CUSTOM_OPENAI_API_KEY, value.trim()).apply()

    var customOpenAiBaseUrl: String
        get() = prefs.getString(KEY_CUSTOM_OPENAI_BASE_URL, AiProviderType.OPENAI_COMPATIBLE.defaultBaseUrl)
            .orEmpty().ifBlank { AiProviderType.OPENAI_COMPATIBLE.defaultBaseUrl }
        set(value) = prefs.edit().putString(
            KEY_CUSTOM_OPENAI_BASE_URL,
            value.trim().ifBlank { AiProviderType.OPENAI_COMPATIBLE.defaultBaseUrl }
        ).apply()

    var customOpenAiModel: String
        get() = prefs.getString(KEY_CUSTOM_OPENAI_MODEL, AiProviderType.OPENAI_COMPATIBLE.defaultModel)
            .orEmpty().ifBlank { AiProviderType.OPENAI_COMPATIBLE.defaultModel }
        set(value) = prefs.edit().putString(
            KEY_CUSTOM_OPENAI_MODEL,
            value.trim().ifBlank { AiProviderType.OPENAI_COMPATIBLE.defaultModel }
        ).apply()

    var aiBatchSize: Int
        get() = prefs.getInt(KEY_AI_BATCH_SIZE, 30).coerceIn(5, 80)
        set(value) = prefs.edit().putInt(KEY_AI_BATCH_SIZE, value.coerceIn(5, 80)).apply()

    var aiConcurrency: Int
        get() = prefs.getInt(KEY_AI_CONCURRENCY, 3).coerceIn(1, 5)
        set(value) = prefs.edit().putInt(KEY_AI_CONCURRENCY, value.coerceIn(1, 5)).apply()

    var aiSkipTechnicalStrings: Boolean
        get() = prefs.getBoolean(KEY_AI_SKIP_TECHNICAL, true)
        set(value) = prefs.edit().putBoolean(KEY_AI_SKIP_TECHNICAL, value).apply()

    var aiCjkOnly: Boolean
        get() = prefs.getBoolean(KEY_AI_CJK_ONLY, true)
        set(value) = prefs.edit().putBoolean(KEY_AI_CJK_ONLY, value).apply()

    var aiDisableThinking: Boolean
        get() = prefs.getBoolean(KEY_AI_DISABLE_THINKING, true)
        set(value) = prefs.edit().putBoolean(KEY_AI_DISABLE_THINKING, value).apply()

    var targetLanguage: String
        get() = prefs.getString(KEY_TARGET_LANG, "Vietnamese").orEmpty().ifBlank { "Vietnamese" }
        set(value) = prefs.edit().putString(KEY_TARGET_LANG, value.trim()).apply()

    var injectVietnameseFont: Boolean
        get() = prefs.getBoolean(KEY_INJECT_VN_FONT, true)
        set(value) = prefs.edit().putBoolean(KEY_INJECT_VN_FONT, value).apply()

    var injectInGameModMenu: Boolean
        get() = prefs.getBoolean(KEY_INJECT_MOD_MENU, true)
        set(value) = prefs.edit().putBoolean(KEY_INJECT_MOD_MENU, value).apply()

    fun toAiTranslationConfig(): AiTranslationConfig {
        return when (aiProvider) {
            AiProviderType.DEEPSEEK -> AiTranslationConfig(
                provider = AiProviderType.DEEPSEEK,
                apiKey = deepseekApiKey,
                baseUrl = deepseekBaseUrl,
                model = deepseekModel,
                targetLanguage = targetLanguage,
                batchSize = aiBatchSize,
                concurrency = aiConcurrency,
                skipTechnicalStrings = aiSkipTechnicalStrings,
                cjkOnly = aiCjkOnly,
                disableThinking = aiDisableThinking,
                anthropicProtocol = BuildConfig.DEFAULT_DEEPSEEK_ANTHROPIC_PROTOCOL
            )
            AiProviderType.GEMINI -> AiTranslationConfig(
                provider = AiProviderType.GEMINI,
                apiKey = geminiApiKey,
                baseUrl = AiProviderType.GEMINI.defaultBaseUrl,
                model = AiProviderType.GEMINI.defaultModel,
                targetLanguage = targetLanguage,
                batchSize = aiBatchSize,
                concurrency = aiConcurrency,
                skipTechnicalStrings = aiSkipTechnicalStrings,
                cjkOnly = aiCjkOnly,
                disableThinking = aiDisableThinking
            )
            AiProviderType.OPENAI_COMPATIBLE -> AiTranslationConfig(
                provider = AiProviderType.OPENAI_COMPATIBLE,
                apiKey = customOpenAiApiKey,
                baseUrl = customOpenAiBaseUrl,
                model = customOpenAiModel,
                targetLanguage = targetLanguage,
                batchSize = aiBatchSize,
                concurrency = aiConcurrency,
                skipTechnicalStrings = aiSkipTechnicalStrings,
                cjkOnly = aiCjkOnly,
                disableThinking = aiDisableThinking
            )
        }
    }

    private companion object {
        const val KEY_AI_PROVIDER = "ai_provider"
        const val KEY_DEEPSEEK_API_KEY = "deepseek_api_key"
        const val KEY_DEEPSEEK_BASE_URL = "deepseek_base_url"
        const val KEY_DEEPSEEK_MODEL = "deepseek_model"
        const val KEY_GEMINI_API_KEY = "gemini_api_key"
        const val KEY_CUSTOM_OPENAI_API_KEY = "custom_openai_api_key"
        const val KEY_CUSTOM_OPENAI_BASE_URL = "custom_openai_base_url"
        const val KEY_CUSTOM_OPENAI_MODEL = "custom_openai_model"
        const val KEY_AI_BATCH_SIZE = "ai_batch_size"
        const val KEY_AI_CONCURRENCY = "ai_concurrency"
        const val KEY_AI_SKIP_TECHNICAL = "ai_skip_technical"
        const val KEY_AI_CJK_ONLY = "ai_cjk_only"
        const val KEY_AI_DISABLE_THINKING = "ai_disable_thinking"
        const val KEY_TARGET_LANG = "target_language"
        const val KEY_INJECT_VN_FONT = "inject_vn_font"
        const val KEY_INJECT_MOD_MENU = "inject_ingame_mod_menu"
    }
}
