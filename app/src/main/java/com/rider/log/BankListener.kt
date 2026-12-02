package com.rider.log

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

/** 은행 앱 입출금 알림을 읽어서 가계부에 넣는다 (새마을금고는 전용 형식, 다른 은행은 일반 형식). 은행이 아닌 앱 알림은 버린다. */
class BankListener : NotificationListenerService() {

    companion object {
        private val BANK_APP = Regex("은행|뱅크|뱅킹|Bank|bank|금고|농협|NH|신협|수협|우체국|KB|국민|신한|SOL|우리|WON|하나|IBK|기업|카카오뱅크|토스뱅크|케이뱅크|SC제일|iM|부산|경남|광주|전북|제주|kbstar|shinhan|wooribank|hanabank|nonghyup|ibk|kakaobank|kbank|viva\\.republica")
        private val CARD_ONLY = Regex("카드(?!.*뱅크)|card")
        private val AD_RX = Regex("이벤트|혜택|광고|쿠폰|추첨|경품|만기|대출|금리|한도|포인트|적립|캐시백|안내드|\\(광고\\)")
        fun isEnabled(ctx: Context): Boolean {
            val flat = Settings.Secure.getString(ctx.contentResolver, "enabled_notification_listeners") ?: return false
            val me = ComponentName(ctx, BankListener::class.java).flattenToString()
            return flat.split(':').any { it.equals(me, ignoreCase = true) }
        }
    }

    override fun onListenerConnected() {
        // 앱이 꺼져 있는 동안 쌓인 알림도 한 번 훑음
        try {
            activeNotifications?.forEach { handle(it) }
        } catch (e: Exception) {
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn != null) handle(sbn)
    }

    private fun handle(sbn: StatusBarNotification) {
        try {
            if (sbn.packageName == packageName) return
            val ex = sbn.notification?.extras ?: return
            val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: ""
            val text = ex.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()
                ?: ex.getCharSequence(Notification.EXTRA_TEXT)?.toString() ?: return
            val label = try {
                packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString()
            } catch (e: Exception) {
                ""
            }
            val who = title + " " + label + " " + sbn.packageName
            val mg = who.contains("새마을") || label.contains("MG")
            // 새마을금고 형식 그대로면 기존 방식, 아니면 은행 앱 알림을 일반 형식으로
            if (mg && Regex("\\[(입금|출금)(취소)?\\]|\\[(승인)?취소\\]").containsMatchIn(text)) {
                Thread { try { if (Money.ingest(this, text) < 0 && Money.parse(text) == null) Money.ingestGeneric(this, title, text, sbn.postTime) } catch (e: Exception) {} }.start()
                return
            }
            if (!BuildConfig.SHARE) return  // 마스터 앱은 새마을금고 형식만 (기존 그대로)
            if (!BANK_APP.containsMatchIn(who) || CARD_ONLY.containsMatchIn(who)) return
            if (AD_RX.containsMatchIn(title + " " + text)) return
            Thread { try { Money.ingestGeneric(this, title, text, sbn.postTime) } catch (e: Exception) {} }.start()
        } catch (e: Exception) {
        }
    }
}
