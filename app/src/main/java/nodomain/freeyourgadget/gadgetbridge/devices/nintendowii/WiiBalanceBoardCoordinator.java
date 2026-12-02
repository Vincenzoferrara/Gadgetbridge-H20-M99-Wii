/*  Copyright (C) 2026 Gadgetbridge contributors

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
package nodomain.freeyourgadget.gadgetbridge.devices.nintendowii;

import android.bluetooth.BluetoothAdapter;
import android.content.Context;
import android.provider.Settings;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

import java.util.regex.Pattern;

import nodomain.freeyourgadget.gadgetbridge.R;
import nodomain.freeyourgadget.gadgetbridge.devices.AbstractBLClassicDeviceCoordinator;
import nodomain.freeyourgadget.gadgetbridge.devices.DeviceCoordinator;
import nodomain.freeyourgadget.gadgetbridge.devices.GenericWeightSampleProvider;
import nodomain.freeyourgadget.gadgetbridge.devices.TimeSampleProvider;
import nodomain.freeyourgadget.gadgetbridge.entities.DaoSession;
import nodomain.freeyourgadget.gadgetbridge.impl.GBDevice;
import nodomain.freeyourgadget.gadgetbridge.impl.GBDeviceCandidate;
import nodomain.freeyourgadget.gadgetbridge.model.WeightSample;
import nodomain.freeyourgadget.gadgetbridge.service.DeviceSupport;
import nodomain.freeyourgadget.gadgetbridge.service.devices.nintendowii.WiiBalanceBoardDeviceSupport;

public class WiiBalanceBoardCoordinator extends AbstractBLClassicDeviceCoordinator {
    private static final Logger LOG = LoggerFactory.getLogger(WiiBalanceBoardCoordinator.class);

    /**
     * The board knows no PIN entry: it derives the PIN from the Bluetooth address of the host it
     * pairs with, taking the address bytes in reverse order (see
     * <a href="https://wiibrew.org/wiki/Wii_Balance_Board">wiibrew</a>).
     *
     * @return the six raw PIN bytes, or {@code null} if the local address is not readable.
     */
    @Nullable
    public static byte[] getPairingPin(@NonNull final Context context) {
        String host = null;
        try {
            final BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter != null) {
                host = adapter.getAddress();
            }
        } catch (final Exception ignored) {
        }
        if (!isUsableAddress(host)) {
            try {
                host = Settings.Secure.getString(context.getContentResolver(), "bluetooth_address");
            } catch (final Exception ignored) {
            }
        }
        if (!isUsableAddress(host)) {
            try {
                host = Settings.Global.getString(context.getContentResolver(), "bluetooth_address");
            } catch (final Exception ignored) {
            }
        }
        if (!isUsableAddress(host)) {
            LOG.warn("Local Bluetooth address unavailable (got {})", host);
            return null;
        }

        final String[] parts = host.trim().split(":");
        if (parts.length != 6) {
            LOG.warn("Unexpected local Bluetooth address {}", host);
            return null;
        }
        try {
            final byte[] pin = new byte[6];
            for (int i = 0; i < 6; i++) {
                pin[i] = (byte) Integer.parseInt(parts[5 - i], 16);
            }
            return pin;
        } catch (final NumberFormatException e) {
            LOG.warn("Unexpected local Bluetooth address {}", host);
            return null;
        }
    }

    private static boolean isUsableAddress(@Nullable final String address) {
        return address != null
                && !address.trim().isEmpty()
                && !"02:00:00:00:00:00".equalsIgnoreCase(address.trim())
                && !"00:00:00:00:00:00".equalsIgnoreCase(address.trim());
    }

    @Override
    protected Pattern getSupportedDeviceName() {
        return Pattern.compile("Nintendo RVL-WBC-01|Nintendo RVL-WBC.*");
    }

    @Override
    public int getBondingStyle() {
        return BONDING_STYLE_BOND;
    }

    @Override
    public int getDeviceNameResource() {
        return R.string.devicetype_nintendo_wii_balance_board;
    }

    @Override
    public int getDefaultIconResource() {
        return R.drawable.ic_device_miscale;
    }

    @Override
    public String getManufacturer() {
        return "Nintendo";
    }

    @Override
    public boolean supportsWeightMeasurement(@NonNull final GBDevice device) {
        return true;
    }

    @Override
    public TimeSampleProvider<? extends WeightSample> getWeightSampleProvider(final GBDevice device, final DaoSession session) {
        return new GenericWeightSampleProvider(device, session);
    }

    @Override
    public boolean supportsCharts(@NonNull final GBDevice device) {
        return true;
    }

    @Override
    public DeviceCoordinator.DeviceKind getDeviceKind(@NonNull final GBDevice device) {
        return DeviceCoordinator.DeviceKind.SCALE;
    }

    @NonNull
    @Override
    public DeviceSupport createDeviceSupport(@NonNull final GBDevice device) {
        return new WiiBalanceBoardDeviceSupport();
    }
}
