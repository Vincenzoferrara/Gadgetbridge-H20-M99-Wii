/*  Copyright (C) 2026 Freeyourgadget

    This file is part of Gadgetbridge.

    Gadgetbridge is free software: you can redistribute it and/or modify
    it under the terms of the GNU Affero General Public License as published
    by the Free Software Foundation, either version 3 of the License, or
    (at your option) any later version.

    Gadgetbridge is distributed in the hope that it will be useful,
    but WITHOUT ANY WARRANTY; without even the implied warranty of
    MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
    GNU Affero General Public License for more details.

    You should have received a copy of the GNU Affero General Public License
    along with this program.  If not, see <https://www.gnu.org/licenses/>. */
package nodomain.freeyourgadget.gadgetbridge.devices.m99_custom_apk;

import android.bluetooth.le.ScanFilter;
import android.os.ParcelUuid;

import androidx.annotation.NonNull;

import java.util.Collection;
import java.util.Collections;
import java.util.regex.Pattern;

import nodomain.freeyourgadget.gadgetbridge.R;
import nodomain.freeyourgadget.gadgetbridge.devices.AbstractBLEDeviceCoordinator;
import nodomain.freeyourgadget.gadgetbridge.devices.GenericSpo2SampleProvider;
import nodomain.freeyourgadget.gadgetbridge.devices.SampleProvider;
import nodomain.freeyourgadget.gadgetbridge.devices.TimeSampleProvider;
import nodomain.freeyourgadget.gadgetbridge.devices.gloryfit.GloryFitActivitySampleProvider;
import nodomain.freeyourgadget.gadgetbridge.entities.DaoSession;
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice;
import nodomain.freeyourgadget.gadgetbridge.impl.GBDeviceCandidate;
import nodomain.freeyourgadget.gadgetbridge.model.ActivitySample;
import nodomain.freeyourgadget.gadgetbridge.model.Spo2Sample;
import nodomain.freeyourgadget.gadgetbridge.service.DeviceSupport;
import nodomain.freeyourgadget.gadgetbridge.service.devices.m99_custom_apk.M99CustomApkDeviceSupport;

/**
 * Coordinator for the provisional M99_CUSTOM_APK device type.
 *
 * <p>This targets watches running the custom Gadgetbridge Watch APK and speaking
 * protocol v0 over Nordic UART Service. Discovery is intentionally conservative to
 * avoid claiming stock HSC_H20 devices.</p>
 *
 * <p>TODO: refine discovery once real watch advertises a stable name/MAC pattern.
 * Do not broaden to generic "M99"/"H20" names because they collide with HSC_H20.</p>
 */
public class M99CustomApkCoordinator extends AbstractBLEDeviceCoordinator {

    // Conservative: only match explicit custom-APK names. Generic M99/H20 names are owned by HSC_H20.
    private static final Pattern DEVICE_NAME = Pattern.compile(
            ".*(Gadgetbridge\\s*Watch|GBW[-_ ]?M99|M99[-_ ]?Custom(\\s*APK)?).*",
            Pattern.CASE_INSENSITIVE
    );

    @NonNull
    @Override
    public Collection<? extends ScanFilter> createBLEScanFilters() {
        // NUS is shared by many devices; narrow name pattern in getSupportedDeviceName() is the real guard.
        final ParcelUuid nus = new ParcelUuid(M99CustomApkConstants.UUID_SERVICE_NUS);
        final ScanFilter filter = new ScanFilter.Builder().setServiceUuid(nus).build();
        return Collections.singletonList(filter);
    }

    @Override
    protected Pattern getSupportedDeviceName() {
        return DEVICE_NAME;
    }

    @Override
    public int getBondingStyle() {
        // Conservative: ask user; custom APK pairing/bonding policy may evolve.
        return BONDING_STYLE_ASK;
    }

    @Override
    public boolean supports(@NonNull final GBDeviceCandidate candidate) {
        // Extra guard: never claim devices that clearly look like stock HSC names if name regex changes.
        final String name = candidate.getName();
        if (name != null && name.matches("(?i).*(ROGBID|HISPORT).*") && !DEVICE_NAME.matcher(name).matches()) {
            return false;
        }
        return super.supports(candidate);
    }

    @Override
    public int getDeviceNameResource() {
        return R.string.devicetype_m99_custom_apk;
    }

    @Override
    public int getDefaultIconResource() {
        // TODO: add dedicated icon; reuse generic smartwatch icon for skeleton.
        return R.drawable.ic_device_miwatch;
    }

    @Override
    public String getManufacturer() {
        return "Gadgetbridge";
    }

    @Override
    public DeviceKind getDeviceKind(@NonNull final GBDevice device) {
        return DeviceKind.WATCH;
    }

    @NonNull
    @Override
    public DeviceSupport createDeviceSupport(final GBDevice device) {
        return new M99CustomApkDeviceSupport();
    }

    @Override
    public boolean supportsDataFetching(@NonNull final GBDevice device) {
        return false; // sync_req/sync_ack exist but full DB sync mapping still WIP
    }

    @Override
    public boolean supportsActivityTracking(@NonNull final GBDevice device) {
        return true;
    }

    @Override
    public boolean supportsStepCounter(@NonNull final GBDevice device) {
        return true;
    }

    @Override
    public boolean supportsHeartRateMeasurement(@NonNull final GBDevice device) {
        return true;
    }

    @Override
    public boolean supportsRealtimeData(@NonNull final GBDevice device) {
        return true;
    }

    @Override
    public boolean supportsSpo2(@NonNull final GBDevice device) {
        return true;
    }

    @Override
    public boolean supportsSleepMeasurement(@NonNull final GBDevice device) {
        // Watch emits heuristic sleep_stage samples (derived, not medical-grade).
        return true;
    }

    @Override
    public int[] getSupportedDeviceSpecificSettings(final GBDevice device) {
        return new int[0];
    }

    @Override
    public boolean supportsAppNotifications(@NonNull final GBDevice device) {
        return true;
    }

    @NonNull
    @Override
    public TimeSampleProvider<? extends Spo2Sample> getSpo2SampleProvider(@NonNull final GBDevice device, @NonNull final DaoSession session) {
        return new GenericSpo2SampleProvider(device, session);
    }

    @Override
    public SampleProvider<? extends ActivitySample> getSampleProvider(final GBDevice device, final DaoSession session) {
        return new GloryFitActivitySampleProvider(device, session);
    }
}
