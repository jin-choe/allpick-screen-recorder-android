package org.allpick.screenrecorder

import android.app.Activity
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

data class AllpickPromoApp(
    val packageId: String,
    val name: String,
    val subtitle: String,
    val badge: String,
    val accentHex: String,
    val playUrl: String,
    val live: Boolean
)

/**
 * Dynamically renders "Allpick 다른 무료 앱" Google Play Store cards at the bottom of the screen.
 * Controlled remotely via https://tools.allpick.org/apps.json so only Play-live apps are shown.
 */
object AllpickCrossPromo {
    private const val CATALOG_URL = "https://tools.allpick.org/apps.json"
    private const val PREFS_NAME = "allpick_cross_promo"
    private const val KEY_CACHED_JSON = "catalog_json_v1"
    private val ioExecutor = Executors.newSingleThreadExecutor()

    fun attach(activity: Activity, container: LinearLayout?) {
        if (container == null) return
        if (AdFreeBillingManager.isAdFree(activity)) {
            container.removeAllViews()
            container.visibility = View.GONE
            return
        }
        val currentPkg = activity.packageName
        val prefs = activity.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

        prefs.getString(KEY_CACHED_JSON, null)?.let { cached ->
            render(activity, container, parseLiveApps(cached, currentPkg))
        }

        if (Build.FINGERPRINT.contains("robolectric", ignoreCase = true)) return

        ioExecutor.execute {
            val fresh = fetchCatalogJson() ?: return@execute
            prefs.edit().putString(KEY_CACHED_JSON, fresh).apply()
            val apps = parseLiveApps(fresh, currentPkg)
            Handler(Looper.getMainLooper()).post {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    if (AdFreeBillingManager.isAdFree(activity)) {
                        container.removeAllViews()
                        container.visibility = View.GONE
                    } else {
                        render(activity, container, apps)
                    }
                }
            }
        }
    }

    internal fun parseLiveApps(jsonStr: String, currentPackage: String): List<AllpickPromoApp> {
        return try {
            val root = JSONObject(jsonStr)
            val arr = root.optJSONArray("apps") ?: return emptyList()
            val list = ArrayList<AllpickPromoApp>(arr.length())
            for (i in 0 until arr.length()) {
                val obj = arr.optJSONObject(i) ?: continue
                val pkg = obj.optString("packageId", "").trim()
                val live = obj.optBoolean("live", false)
                if (!live || pkg.isEmpty() || pkg == currentPackage) continue
                val name = obj.optString("name", "").trim()
                if (name.isEmpty()) continue
                list.add(
                    AllpickPromoApp(
                        packageId = pkg,
                        name = name,
                        subtitle = obj.optString("subtitle", "").trim(),
                        badge = obj.optString("badge", "Allpick").trim(),
                        accentHex = obj.optString("accent", "#2563EB").trim(),
                        playUrl = obj.optString(
                            "playUrl",
                            "https://play.google.com/store/apps/details?id=$pkg"
                        ).trim(),
                        live = true
                    )
                )
            }
            list
        } catch (_: Throwable) {
            emptyList()
        }
    }

    private fun fetchCatalogJson(): String? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(CATALOG_URL).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 5000
                readTimeout = 5000
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode == HttpURLConnection.HTTP_OK) {
                conn.inputStream.bufferedReader(Charsets.UTF_8).use { it.readText() }
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun render(activity: Activity, container: LinearLayout, apps: List<AllpickPromoApp>) {
        container.removeAllViews()
        if (apps.isEmpty()) {
            container.visibility = View.GONE
            return
        }
        container.visibility = View.VISIBLE
        val d = activity.resources.displayMetrics.density
        fun dp(v: Int): Int = (v * d).toInt()

        val wrapper = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {
                setColor(Color.parseColor("#FFFFFF"))
                cornerRadius = dp(16).toFloat()
                setStroke(dp(1), Color.parseColor("#E2E8F0"))
            }
            setPadding(dp(14), dp(12), dp(14), dp(14))
        }

        val titleTv = TextView(activity).apply {
            text = activity.getString(R.string.cross_promo_title)
            setTextColor(Color.parseColor("#0F172A"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
            setTypeface(typeface, Typeface.BOLD)
            includeFontPadding = false
        }
        val subTv = TextView(activity).apply {
            text = activity.getString(R.string.cross_promo_subtitle)
            setTextColor(Color.parseColor("#64748B"))
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
            setPadding(0, dp(2), 0, dp(10))
            includeFontPadding = false
        }
        wrapper.addView(titleTv)
        wrapper.addView(subTv)

        val scroll = HorizontalScrollView(activity).apply {
            isHorizontalScrollBarEnabled = false
            overScrollMode = View.OVER_SCROLL_NEVER
        }
        val row = LinearLayout(activity).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }

        apps.forEachIndexed { idx, app ->
            val accent = parseColorSafe(app.accentHex, Color.parseColor("#2563EB"))
            val card = LinearLayout(activity).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(dp(168), ViewGroup.LayoutParams.WRAP_CONTENT).apply {
                    if (idx > 0) marginStart = dp(10)
                }
                background = GradientDrawable().apply {
                    setColor(Color.parseColor("#F8FAFC"))
                    cornerRadius = dp(12).toFloat()
                    setStroke(dp(1), Color.parseColor("#E2E8F0"))
                }
                setPadding(dp(12), dp(10), dp(12), dp(10))
                isClickable = true
                isFocusable = true
                setOnClickListener { openPlayStore(activity, app) }
            }

            val badgeTv = TextView(activity).apply {
                text = app.badge
                setTextColor(accent)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                background = GradientDrawable().apply {
                    setColor(Color.argb(26, Color.red(accent), Color.green(accent), Color.blue(accent)))
                    cornerRadius = dp(99).toFloat()
                }
                setPadding(dp(8), dp(3), dp(8), dp(3))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            val nameTv = TextView(activity).apply {
                text = app.name
                setTextColor(Color.parseColor("#0F172A"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 14f)
                setTypeface(typeface, Typeface.BOLD)
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, dp(6), 0, dp(2))
            }

            val descTv = TextView(activity).apply {
                text = app.subtitle
                setTextColor(Color.parseColor("#475569"))
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                maxLines = 2
                ellipsize = TextUtils.TruncateAt.END
                setPadding(0, 0, 0, dp(8))
            }

            val ctaTv = TextView(activity).apply {
                text = activity.getString(R.string.cross_promo_cta)
                setTextColor(Color.WHITE)
                setTextSize(TypedValue.COMPLEX_UNIT_SP, 11.5f)
                setTypeface(typeface, Typeface.BOLD)
                gravity = Gravity.CENTER
                maxLines = 1
                ellipsize = TextUtils.TruncateAt.END
                background = GradientDrawable().apply {
                    setColor(accent)
                    cornerRadius = dp(8).toFloat()
                }
                setPadding(dp(8), dp(6), dp(8), dp(6))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }

            card.addView(badgeTv)
            card.addView(nameTv)
            card.addView(descTv)
            card.addView(ctaTv)
            row.addView(card)
        }

        scroll.addView(row)
        wrapper.addView(scroll)
        container.addView(
            wrapper,
            LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        )
    }

    private fun openPlayStore(activity: Activity, app: AllpickPromoApp) {
        try {
            activity.startActivity(
                Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${app.packageId}")).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            )
        } catch (_: ActivityNotFoundException) {
            try {
                activity.startActivity(
                    Intent(Intent.ACTION_VIEW, Uri.parse(app.playUrl)).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                )
            } catch (_: Throwable) {
            }
        } catch (_: Throwable) {
        }
    }

    private fun parseColorSafe(hex: String, fallback: Int): Int {
        return try {
            Color.parseColor(hex)
        } catch (_: Throwable) {
            fallback
        }
    }
}
