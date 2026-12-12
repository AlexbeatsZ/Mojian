package com.meta.inklab

import org.json.JSONObject

/** Only reusable choices are retained; image IDs belong to the current output scope. */
object PrintPreferences {
    fun save(options: ExportOptions): String = JSONObject().apply {
        put("scope", options.scope.name); put("paper", options.paper.name)
        put("landscape", options.landscape); put("marginMm", 0)
        put("trimTrailingBlank", options.trimTrailingBlank); put("pageRange", options.pageRange)
        put("hideBackgroundFormat", options.hideBackgroundFormat)
        put("backgroundFormatPolicyVersion", 1)
    }.toString()

    fun restore(json: String?): ExportOptions {
        val saved = runCatching { JSONObject(json.orEmpty()) }.getOrNull()
            ?: return ExportOptions(printing = true, marginMm = 0f, hideBackgroundFormat = true)
        return ExportOptions(
            scope = when (saved.optString("scope")) {
                "SECTION", "NOTEBOOK" -> ExportScope.SECTION
                else -> ExportScope.PAGE
            },
            paper = runCatching { ExportPaper.valueOf(saved.optString("paper")) }.getOrDefault(ExportPaper.AUTO),
            landscape = saved.optBoolean("landscape", false),
            marginMm = 0f,
            trimTrailingBlank = saved.optBoolean("trimTrailingBlank", true),
            pageRange = saved.optString("pageRange", ""), printing = true,
            hideBackgroundFormat = saved.optInt("backgroundFormatPolicyVersion", 0) < 1 ||
                saved.optBoolean("hideBackgroundFormat", true))
    }
}
