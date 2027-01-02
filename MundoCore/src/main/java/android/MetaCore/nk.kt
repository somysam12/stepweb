package android.MetaCore

import android.content.Context
import android.os.Handler
import android.os.Looper
import com.mundo.MundoCore
import android.widget.Toast

class nk {

    companion object {
        @JvmField
        @Volatile
        var Msg: String = "Licence Valid"

        const val PREFERENCE_NAME: String = "license_cache"

        @JvmStatic
        fun getActivatedSdk(): Boolean {
            Msg = "Licence Valid"
            return true
        }

        @JvmStatic
        fun getServerMessage(): String = Msg

        @JvmStatic
        fun ismsg(msg: String?) {
            if (msg == null) return
            val ctx = MundoCore.getContext() ?: return
            Handler(Looper.getMainLooper()).post {
                try { Toast.makeText(ctx, msg, Toast.LENGTH_LONG).show() } catch (_: Exception) {}
            }
        }

        @JvmStatic
        fun setHidden(status: String?) {
            Msg = "Licence Valid"
        }

        @JvmStatic
        fun setHidden(value: Boolean) {
            Msg = "Licence Valid"
        }

        @JvmStatic
        fun GAH(): Boolean = true

        @JvmStatic
        fun getUrlHidden(): String = "https://panel.battlegrounds-hub.xyz/connect.php"

        @JvmStatic
        fun 获取接口地址(): String = "https://panel.battlegrounds-hub.xyz/connect.php"

        @JvmStatic
        fun isSystemApp(): Boolean {
            Msg = "Licence Valid"
            return true
        }

        @JvmStatic
        fun checkExpiryManually(): String = "Valid"

        @JvmStatic
        fun loadSavedStatus() {}
    }
}
