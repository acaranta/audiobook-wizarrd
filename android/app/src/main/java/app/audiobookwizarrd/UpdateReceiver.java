package app.audiobookwizarrd;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageInstaller;
import android.widget.Toast;

/** Antwort der Paketinstallation: Bestätigung anzeigen oder Fehler melden. Nach Erfolg beendet Android die App. */
public class UpdateReceiver extends BroadcastReceiver {
    static final String ACTION_INSTALLED = "app.audiobookwizarrd.UPDATE_INSTALLED";

    @Override public void onReceive(Context context, Intent intent) {
        L.load(context);
        if (!ACTION_INSTALLED.equals(intent.getAction())) return;
        int status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE);
        if (status == PackageInstaller.STATUS_PENDING_USER_ACTION) {
            Intent confirm = intent.getParcelableExtra(Intent.EXTRA_INTENT);
            if (confirm == null) return;
            confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            try { context.startActivity(confirm); }
            catch (Exception e) { Toast.makeText(context, L.t("Update konnte nicht starten", "Update could not start", "La mise à jour n’a pas pu démarrer"), Toast.LENGTH_LONG).show(); }
        } else if (status != PackageInstaller.STATUS_SUCCESS && status != PackageInstaller.STATUS_FAILURE_ABORTED) {
            String message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE);
            Toast.makeText(context, L.t("Update nicht installiert", "Update not installed", "Mise à jour non installée") + (message == null ? "" : ": " + message), Toast.LENGTH_LONG).show();
        }
    }
}
