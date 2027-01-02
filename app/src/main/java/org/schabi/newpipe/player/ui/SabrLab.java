// SPDX-License-Identifier: GPL-3.0-or-later
package org.schabi.newpipe.player.ui;

import android.app.Activity;
import android.view.View;
import android.widget.CheckBox;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import androidx.annotation.Nullable;
import androidx.appcompat.app.AlertDialog;

import org.schabi.newpipe.R;
import org.schabi.newpipe.player.Player;
import org.schabi.newpipe.player.datasource.sabr.SabrBatch;
import org.schabi.newpipe.player.mediaitem.StreamInfoTag;
import org.schabi.newpipe.player.resolver.SabrPlayback;
import org.schabi.newpipe.util.external_communication.ShareUtils;

/** The main player and settings share one in-process test plan. */
public final class SabrLab {
    private SabrLab() { }

    public static void show(final Activity activity, @Nullable final Player player) {
        if (!SabrPlayback.isEnabled(activity) || activity.isFinishing() || activity.isDestroyed()) {
            return;
        }
        final View view = activity.getLayoutInflater().inflate(R.layout.sabr_lab, null);
        final TextView count = view.findViewById(R.id.sabr_count);
        count.setText(activity.getString(R.string.sabr_count,
                SabrBatch.size(), SabrBatch.LIMIT, SabrBatch.omitted()));
        final CheckBox collect = view.findViewById(R.id.sabr_collect);
        final Spinner speed = view.findViewById(R.id.sabr_speed);
        final CheckBox pause30 = view.findViewById(R.id.sabr_pause30);
        final CheckBox pause90 = view.findViewById(R.id.sabr_pause90);
        final CheckBox dense = view.findViewById(R.id.sabr_dense);
        final var plan = SabrBatch.options();
        if (plan != null) {
            speed.setSelection(plan.speed.ordinal());
            pause30.setChecked(plan.pause30);
            pause90.setChecked(plan.pause90);
            dense.setChecked(plan.dense);
        }
        for (final View option : new View[]{speed, pause30, pause90, dense}) {
            option.setEnabled(plan != null);
        }
        collect.setChecked(plan != null);
        collect.setOnCheckedChangeListener((button, checked) -> {
            speed.setEnabled(checked);
            pause30.setEnabled(checked);
            pause90.setEnabled(checked);
            dense.setEnabled(checked);
        });
        final AlertDialog dialog = new AlertDialog.Builder(activity)
                .setTitle(R.string.sabr_lab)
                .setView(view)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.sabr_apply, (ignored, which) -> {
                    if (SabrPlayback.isEnabled(activity)) {
                        SabrBatch.configure(collect.isChecked() ? new SabrBatch.Options(
                                SabrBatch.Speed.values()[speed.getSelectedItemPosition()],
                                dense.isChecked(), pause30.isChecked(), pause90.isChecked())
                                : null);
                        if (player != null && !player.isStopped()) {
                            player.triggerProgressUpdate();
                        }
                    }
                }).create();
        final TextView audio = view.findViewById(R.id.sabr_audio_probe);
        final boolean armed = SabrBatch.audioArmed();
        audio.setText(armed ? R.string.sabr_audio_cancel : R.string.sabr_audio_probe);
        final View elapsed = view.findViewById(R.id.sabr_audio_elapsed);
        final View rate = view.findViewById(R.id.sabr_audio_rate);
        final CheckBox half = view.findViewById(R.id.sabr_audio_half);
        elapsed.setVisibility(armed ? View.GONE : View.VISIBLE);
        rate.setVisibility(armed ? View.GONE : View.VISIBLE);
        half.setVisibility(armed ? View.GONE : View.VISIBLE);
        final View.OnClickListener arm = v -> {
            if (SabrPlayback.isEnabled(activity)) {
                if (v == audio) {
                    SabrBatch.armAudio(!armed);
                } else {
                    SabrBatch.armAudio(v == rate ? SabrBatch.AudioMode.C_RATE
                            : SabrBatch.AudioMode.B_ELAPSED, half.isChecked());
                }
                if (!armed) {
                    Toast.makeText(activity, R.string.sabr_audio_armed, Toast.LENGTH_LONG).show();
                }
            }
            dialog.dismiss();
        };
        audio.setOnClickListener(arm);
        elapsed.setOnClickListener(arm);
        rate.setOnClickListener(arm);
        final View marker = view.findViewById(R.id.sabr_mark);
        if (player == null || plan == null) {
            marker.setVisibility(View.GONE);
        } else {
            marker.setOnClickListener(v -> {
                final var log = StreamInfoTag.logOf(player.getCurrentMetadata());
                if (log != null && log.plan() != null && !player.isStopped()) {
                    log.mark(player.getExoPlayer().getCurrentPosition());
                    Toast.makeText(activity, R.string.sabr_marked, Toast.LENGTH_SHORT).show();
                }
            });
        }
        final View copy = view.findViewById(R.id.sabr_copy_batch);
        copy.setEnabled(SabrBatch.size() > 0);
        copy.setOnClickListener(v -> {
            final String report = SabrPlayback.batchReport(activity, false);
            if (!report.isEmpty()) {
                ShareUtils.copyToClipboard(activity, report);
            }
        });
        final View clear = view.findViewById(R.id.sabr_clear_batch);
        clear.setEnabled(armed || plan != null || SabrBatch.size() > 0);
        clear.setOnClickListener(v -> new AlertDialog.Builder(activity)
                .setMessage(R.string.sabr_clear_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(android.R.string.ok, (ignored, which) -> {
                    SabrBatch.clear();
                    if (player != null && !player.isStopped()) {
                        player.triggerProgressUpdate();
                    }
                    dialog.dismiss();
                }).show());
        dialog.show();
    }
}
