package ai.samvix.rec

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.telephony.TelephonyManager

class CallEndReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == TelephonyManager.ACTION_PHONE_STATE_CHANGED &&
            i.getStringExtra(TelephonyManager.EXTRA_STATE) == TelephonyManager.EXTRA_STATE_IDLE
        ) SyncWorker.runSoon(c, 30)   // give the recorder time to save the file
    }
}
