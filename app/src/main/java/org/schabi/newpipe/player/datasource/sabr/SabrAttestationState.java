/*
 * SPDX-License-Identifier: GPL-3.0-or-later
 */

package org.schabi.newpipe.player.datasource.sabr;

/**
 * Local terminal attestation requirement for one logical playback source.
 * A server refusal is not cleared by closing a loader, seeking, or changing credentials.
 * This is not a proof provider or evidence of server acceptance.
 */
final class SabrAttestationState {
    private volatile boolean required;

    void requireAttestation() {
        required = true;
    }

    boolean requiresAttestation() {
        return required;
    }
}
