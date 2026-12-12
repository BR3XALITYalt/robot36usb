/*
Robot36

Copyright 2024 Ahmet Inan <xdsopl@gmail.com>
*/

package xdsopl.robot36;

import android.Manifest;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.ComponentName;
import android.content.ContentResolver;
import android.content.ContentValues;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.content.pm.PackageInfo;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;
import android.text.Html;
import android.text.method.LinkMovementMethod;
import android.view.Gravity;
import android.view.LayoutInflater;
import android.view.Menu;
import android.view.MenuItem;
import android.view.View;
import android.widget.ImageView;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import androidx.activity.EdgeToEdge;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.annotation.NonNull;
import androidx.annotation.Nullable;
import androidx.annotation.RequiresApi;
import androidx.annotation.RequiresPermission;
import androidx.annotation.WorkerThread;
import androidx.appcompat.app.AlertDialog;
import androidx.appcompat.app.AppCompatActivity;
import androidx.appcompat.app.AppCompatDelegate;
import androidx.appcompat.widget.ShareActionProvider;
import androidx.core.app.ActivityCompat;
import androidx.core.content.ContextCompat;
import androidx.core.graphics.Insets;
import androidx.core.os.LocaleListCompat;
import androidx.core.view.MenuItemCompat;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends AppCompatActivity {

	private static final int AUDIO_SOURCE_USB = -1;
	private static final String ACTION_USB_PERMISSION = "xdsopl.robot36.USB_PERMISSION";

	private UsbManager usbManager;
	private UsbDevice pendingUsbDevice;
	private boolean pendingUsbCapture;
	private boolean usbReceiverRegistered;
	private UsbDevice selectedUsbAudioDevice;
	private UsbDeviceConnection usbCaptureConnection;
	private UsbInterface usbCaptureInterface;
	private UsbEndpoint usbCaptureEndpoint;
	private UsbIsoCapture usbIsoCapture;
	private Thread usbCaptureThread;
	private volatile boolean usbCaptureRunning;
	private int usbHostVendorId = -1;
	private int usbHostProductId = -1;
	private final BroadcastReceiver usbReceiver = new BroadcastReceiver() {
		@Override
		public void onReceive(Context context, Intent intent) {
			String action = intent.getAction();
			UsbDevice device = intent.getParcelableExtra(UsbManager.EXTRA_DEVICE);
			if (ACTION_USB_PERMISSION.equals(action)) {
				boolean granted = intent.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false);
				boolean startCapture = pendingUsbCapture;
				pendingUsbDevice = null;
				pendingUsbCapture = false;
				if (granted && device != null) {
					if (startCapture)
						startUsbAudioCapture(device);
					else
						showUsbHostDeviceReport(device);
				} else {
					setStatus(R.string.usb_host_permission_denied);
				}
			} else if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(action) && device != null) {
				if (pendingUsbDevice != null &&
						device.getDeviceName().equals(pendingUsbDevice.getDeviceName())) {
					pendingUsbDevice = null;
					pendingUsbCapture = false;
				}
				if (selectedUsbAudioDevice != null &&
						device.getDeviceName().equals(selectedUsbAudioDevice.getDeviceName())) {
					stopUsbAudioCapture();
					selectedUsbAudioDevice = null;
					usbHostVendorId = -1;
					usbHostProductId = -1;
					setStatus(R.string.usb_capture_disconnected);
				}
			}
		}
	};

	private Bitmap scopeBitmap;
	private PixelBuffer scopeBuffer;
	private ImageView scopeView;
	private Bitmap waterfallPlotBitmap;
	private PixelBuffer waterfallPlotBuffer;
	private ImageView waterfallPlotView;
	private Bitmap peakMeterBitmap;
	private PixelBuffer peakMeterBuffer;
	private ImageView peakMeterView;
	private PixelBuffer imageBuffer;
	private ShortTimeFourierTransform stft;
	private short[] shortBuffer;
	private float[] recordBuffer;
	private AudioRecord audioRecord;
	private AudioManager audioManager;
	private int usbDeviceId = -1;
	private int activeUsbDeviceId = -1;
	private AudioTrack audioTrack;
	private PcmFileReader fileReader;
	private MediaProjection projection;
	private ServiceConnection captureConnection;
	private Decoder decoder;
	private Menu menu;
	private String currentMode;
	private String language;
	private Complex input;
	private int recordRate;
	private int recordChannel;
	private int channelSelect;
	private int audioSource;
	private int audioFormat;
	private int fgColor;
	private int thinColor;
	private int tintColor;
	private boolean autoSave;
	private boolean showSpectrogram;
	private boolean playbackCapture;
	private boolean recordCapturing;
	private long fileFramesQueued;
	private boolean turboRequested;
	private final Handler handler = new Handler(Looper.getMainLooper());
	private final AudioDeviceCallback audioDeviceCallback = new AudioDeviceCallback() {
		@Override public void onAudioDevicesAdded(AudioDeviceInfo[] addedDevices) { refreshUsbAudioRoute(); }
		@Override public void onAudioDevicesRemoved(AudioDeviceInfo[] removedDevices) { refreshUsbAudioRoute(); }
	};

	private void refreshUsbAudioRoute() {
		if (audioSource != AUDIO_SOURCE_USB && fileReader == null) {
			activeUsbDeviceId = -1;
			initAudioRecord();
		}
	}

	private List<AudioDeviceInfo> getAllInputDevices() {
		List<AudioDeviceInfo> devices = new ArrayList<>();
		if (audioManager == null)
			return devices;
		for (AudioDeviceInfo device : audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS))
			if (device.isSource())
				devices.add(device);
		return devices;
	}

	private boolean isExternalInputType(int type) {
		switch (type) {
			case AudioDeviceInfo.TYPE_WIRED_HEADSET:
			case AudioDeviceInfo.TYPE_LINE_ANALOG:
			case AudioDeviceInfo.TYPE_LINE_DIGITAL:
			case AudioDeviceInfo.TYPE_USB_DEVICE:
			case AudioDeviceInfo.TYPE_USB_ACCESSORY:
			case AudioDeviceInfo.TYPE_USB_HEADSET:
			case AudioDeviceInfo.TYPE_AUX_LINE:
			case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
			case AudioDeviceInfo.TYPE_BLE_HEADSET:
			case AudioDeviceInfo.TYPE_BUS:
				return true;
			default:
				// Exclude built-in, telephony, and framework-created virtual inputs.
				return false;
		}
	}

	private List<AudioDeviceInfo> getExternalInputDevices() {
		List<AudioDeviceInfo> devices = new ArrayList<>();
		for (AudioDeviceInfo device : getAllInputDevices())
			if (isExternalInputType(device.getType()))
				devices.add(device);
		return devices;
	}

	private String getInputDeviceTypeName(int type) {
		switch (type) {
			case AudioDeviceInfo.TYPE_BUILTIN_MIC:
				return "Built-in microphone";
			case AudioDeviceInfo.TYPE_WIRED_HEADSET:
				return "Wired headset";
			case AudioDeviceInfo.TYPE_WIRED_HEADPHONES:
				return "Wired headphones";
			case AudioDeviceInfo.TYPE_LINE_ANALOG:
				return "Analog line-in";
			case AudioDeviceInfo.TYPE_LINE_DIGITAL:
				return "Digital line-in";
			case AudioDeviceInfo.TYPE_USB_DEVICE:
				return "USB audio device";
			case AudioDeviceInfo.TYPE_USB_ACCESSORY:
				return "USB audio accessory";
			case AudioDeviceInfo.TYPE_USB_HEADSET:
				return "USB headset";
			case AudioDeviceInfo.TYPE_AUX_LINE:
				return "Auxiliary line-in";
			case AudioDeviceInfo.TYPE_BLUETOOTH_SCO:
			case AudioDeviceInfo.TYPE_BLE_HEADSET:
				return "Bluetooth audio input";
			case AudioDeviceInfo.TYPE_TELEPHONY:
				return "Telephony audio";
			case AudioDeviceInfo.TYPE_REMOTE_SUBMIX:
				return "System audio mix";
			default:
				return "Audio device type " + type;
		}
	}

	private String describeInputDevice(AudioDeviceInfo device) {
		CharSequence product = device.getProductName();
		String name = product == null || product.length() == 0
				? getString(R.string.usb_audio_generic_device)
				: product.toString();
		String type = getInputDeviceTypeName(device.getType());
		return getString(R.string.usb_audio_device, name, type, device.getId());
	}

	private AudioDeviceInfo findUsbInputDevice() {
		List<AudioDeviceInfo> devices = getExternalInputDevices();
		for (AudioDeviceInfo device : devices)
			if (device.getId() == usbDeviceId)
				return device;
		if (!devices.isEmpty()) {
			usbDeviceId = devices.get(0).getId();
			return devices.get(0);
		}
		return null;
	}

	private void showUsbInputDiagnostics() {
		List<AudioDeviceInfo> inputs = getAllInputDevices();
		StringBuilder details = new StringBuilder(getString(R.string.usb_audio_not_found_details));
		if (inputs.isEmpty()) {
			details.append('\n').append(getString(R.string.usb_audio_no_inputs_reported));
		} else {
			for (AudioDeviceInfo device : inputs)
				details.append('\n').append('\n').append(describeInputDevice(device));
		}
		new AlertDialog.Builder(this)
				.setTitle(R.string.usb_audio_not_found)
				.setMessage(details.toString())
				.setPositiveButton(R.string.close, null)
				.show();
	}

	private void selectUsbAudioInput() {
		List<AudioDeviceInfo> devices = getExternalInputDevices();
		if (devices.isEmpty()) {
			showUsbInputDiagnostics();
			return;
		}
		CharSequence[] names = new CharSequence[devices.size()];
		for (int i = 0; i < devices.size(); ++i)
			names[i] = describeInputDevice(devices.get(i));
		new AlertDialog.Builder(this)
				.setTitle(R.string.usb_audio_select)
				.setItems(names, (dialog, which) -> {
					usbDeviceId = devices.get(which).getId();
					if (audioSource == AUDIO_SOURCE_USB) {
						activeUsbDeviceId = -1;
						initAudioRecord();
						updateAudioSourceMenu();
					} else {
						setAudioSource(AUDIO_SOURCE_USB);
					}
				})
				.setNegativeButton(R.string.close, null)
				.show();
	}

	private boolean isUsbAudioDevice(UsbDevice device) {
		for (int i = 0; i < device.getInterfaceCount(); ++i)
			if (device.getInterface(i).getInterfaceClass() == UsbConstants.USB_CLASS_AUDIO)
				return true;
		return false;
	}

	private String describeUsbHostDevice(UsbDevice device) {
		String product = "USB audio device";
		try {
			if (device.getProductName() != null && device.getProductName().length() > 0)
				product = device.getProductName();
		} catch (SecurityException ignored) {
		}
		return String.format(Locale.US, "%s (VID:PID %04X:%04X, %d interfaces)",
				product, device.getVendorId(), device.getProductId(), device.getInterfaceCount());
	}

	private void probeUsbAudioDevice() {
		if (usbManager == null) {
			setStatus(R.string.usb_host_unavailable);
			return;
		}
		List<UsbDevice> devices = new ArrayList<>();
		for (UsbDevice device : usbManager.getDeviceList().values())
			if (isUsbAudioDevice(device))
				devices.add(device);

		if (devices.isEmpty()) {
			StringBuilder report = new StringBuilder(getString(R.string.usb_host_no_audio_devices));
			for (UsbDevice device : usbManager.getDeviceList().values())
				report.append("\\n\\n").append(describeUsbHostDevice(device));
			showUsbHostReport(getString(R.string.usb_host_probe_title), report.toString());
			return;
		}

		CharSequence[] names = new CharSequence[devices.size()];
		for (int i = 0; i < devices.size(); ++i)
			names[i] = describeUsbHostDevice(devices.get(i));
		new AlertDialog.Builder(this)
				.setTitle(R.string.usb_host_select_device)
				.setItems(names, (dialog, which) -> requestUsbHostPermission(devices.get(which)))
				.setNegativeButton(R.string.close, null)
				.show();
	}

	private void requestUsbHostPermission(UsbDevice device) {
		requestUsbHostPermission(device, false);
	}

	private void requestUsbHostPermission(UsbDevice device, boolean startCapture) {
		if (usbManager == null || device == null)
			return;
		if (usbManager.hasPermission(device)) {
			if (startCapture)
				startUsbAudioCapture(device);
			else
				showUsbHostDeviceReport(device);
			return;
		}
		pendingUsbDevice = device;
		pendingUsbCapture = startCapture;
		int flags = PendingIntent.FLAG_UPDATE_CURRENT;
		if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S)
			flags |= PendingIntent.FLAG_MUTABLE;
		Intent permissionIntent = new Intent(ACTION_USB_PERMISSION);
		permissionIntent.setPackage(getPackageName());
		PendingIntent pendingIntent = PendingIntent.getBroadcast(this, 0, permissionIntent, flags);
		usbManager.requestPermission(device, pendingIntent);
	}

	private void selectUsbHostAudioInput() {
		if (usbManager == null) {
			setStatus(R.string.usb_host_unavailable);
			return;
		}
		List<UsbDevice> devices = new ArrayList<>();
		for (UsbDevice device : usbManager.getDeviceList().values())
			if (isUsbAudioDevice(device))
				devices.add(device);

		if (devices.isEmpty()) {
			setStatus(R.string.usb_host_no_audio_devices);
			return;
		}
		CharSequence[] names = new CharSequence[devices.size()];
		for (int i = 0; i < devices.size(); ++i)
			names[i] = describeUsbHostDevice(devices.get(i));
		new AlertDialog.Builder(this)
				.setTitle(R.string.usb_host_select_device)
				.setItems(names, (dialog, which) -> {
					stopUsbAudioCapture();
					requestUsbHostPermission(devices.get(which), true);
				})
				.setNegativeButton(R.string.close, null)
				.show();
	}

	private UsbInterface findUsbAudioStreamingInterface(UsbDevice device) {
		for (int i = 0; i < device.getInterfaceCount(); ++i) {
			UsbInterface intf = device.getInterface(i);
			if (intf.getInterfaceClass() != UsbConstants.USB_CLASS_AUDIO ||
					intf.getInterfaceSubclass() != 0x02 ||
					intf.getAlternateSetting() != 1)
				continue;
			for (int endpointIndex = 0; endpointIndex < intf.getEndpointCount(); ++endpointIndex) {
				UsbEndpoint endpoint = intf.getEndpoint(endpointIndex);
				if (endpoint.getDirection() == UsbConstants.USB_DIR_IN &&
						endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_ISOC)
					return intf;
			}
		}
		return null;
	}

	private UsbEndpoint findIsochronousInputEndpoint(UsbInterface intf) {
		for (int i = 0; i < intf.getEndpointCount(); ++i) {
			UsbEndpoint endpoint = intf.getEndpoint(i);
			if (endpoint.getDirection() == UsbConstants.USB_DIR_IN &&
					endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_ISOC)
				return endpoint;
		}
		return null;
	}

	private void startUsbAudioCapture(UsbDevice device) {
		stopUsbAudioCapture();
		closeAudioFile();
		if (playbackCapture)
			stopCapture();
		if (audioRecord != null)
			releaseAudioRecord();

		// The first implementation targets the exact UAC1 PCM layout reported by this adapter.
		if (device.getVendorId() != 0x0C76 || device.getProductId() != 0x161E) {
			setStatus(R.string.usb_capture_unsupported);
			return;
		}

		UsbInterface streamInterface = findUsbAudioStreamingInterface(device);
		UsbEndpoint endpoint = streamInterface == null ? null :
				findIsochronousInputEndpoint(streamInterface);
		if (streamInterface == null || endpoint == null || endpoint.getMaxPacketSize() < 4) {
			setStatus(R.string.usb_capture_unsupported);
			return;
		}

		UsbDeviceConnection connection = usbManager.openDevice(device);
		if (connection == null) {
			setStatus(R.string.usb_capture_open_failed);
			return;
		}
		boolean claimed = false;
		UsbIsoCapture capture = null;
		try {
			claimed = connection.claimInterface(streamInterface, true);
			if (!claimed || !connection.setInterface(streamInterface)) {
				setStatus(R.string.usb_capture_interface_failed);
				connection.close();
				return;
			}

			// UAC1 endpoint sampling-frequency control: 48,000 Hz as a 24-bit little-endian value.
			byte[] sampleRate = new byte[] {(byte) 0x80, (byte) 0xBB, 0x00};
			int sampleRateResult = connection.controlTransfer(
					0x22, 0x01, 0x0100, endpoint.getAddress(), sampleRate, 3, 1000);
			if (sampleRateResult != 3) {
				setStatus(R.string.usb_capture_rate_failed);
				connection.releaseInterface(streamInterface);
				connection.close();
				return;
			}

			capture = new UsbIsoCapture();
			int maxPacketSize = endpoint.getMaxPacketSize() & 0x07FF;
			if (!capture.open(connection.getFileDescriptor(), endpoint.getAddress(),
					maxPacketSize, 8, 8)) {
				setStatus(R.string.usb_capture_start_failed);
				connection.releaseInterface(streamInterface);
				connection.close();
				return;
			}

			selectedUsbAudioDevice = device;
			usbHostVendorId = device.getVendorId();
			usbHostProductId = device.getProductId();
			usbCaptureConnection = connection;
			usbCaptureInterface = streamInterface;
			usbCaptureEndpoint = endpoint;
			usbIsoCapture = capture;
			audioSource = AUDIO_SOURCE_USB;
			playbackCapture = false;
			recordRate = 48000;
			updateAudioSourceMenu();
			updateRecordRateMenu();
			int frameCount = recordRate / 50;
			int outputChannels = recordChannel == 0 ? 1 : 2;
			recordBuffer = new float[frameCount * outputChannels];
			shortBuffer = null;
			channelSelect = recordChannel;
			decoder = new Decoder(scopeBuffer, imageBuffer, getString(R.string.raw_mode), recordRate);
			decoder.setMode(currentMode);
			stft = new ShortTimeFourierTransform(recordRate / binWidthHz, 3);

			usbCaptureRunning = true;
			final UsbIsoCapture activeCapture = capture;
			usbCaptureThread = new Thread(() -> runUsbAudioCapture(activeCapture),
					"Robot36UsbCapture");
			usbCaptureThread.start();
			setStatus(R.string.usb_capture_listening);
		} catch (RuntimeException | LinkageError e) {
			if (capture != null)
				capture.close();
			if (claimed)
				connection.releaseInterface(streamInterface);
			connection.close();
			setStatus(getString(R.string.usb_capture_start_failed) + ": " + e.getMessage());
		}
	}

	private void runUsbAudioCapture(UsbIsoCapture capture) {
		byte[] transfer = new byte[1600];
		byte[] pending = new byte[1604];
		int pendingBytes = 0;
		final int framesPerBlock = 48000 / 50;
		final int outputChannels = recordChannel == 0 ? 1 : 2;
		float[] block = new float[framesPerBlock * outputChannels];
		int blockFrames = 0;

		while (usbCaptureRunning) {
			int count = capture.read(transfer);
			if (count < 0) {
				if (usbCaptureRunning) {
					usbCaptureRunning = false;
					handler.post(() -> {
						stopUsbAudioCapture();
						if (audioSource == AUDIO_SOURCE_USB)
							setStatus(R.string.usb_capture_disconnected);
					});
				}
				return;
			}
			if (count == 0)
				continue;
			if (pendingBytes + count > pending.length) {
				pendingBytes = 0;
				continue;
			}
			System.arraycopy(transfer, 0, pending, pendingBytes, count);
			pendingBytes += count;
			int usableBytes = pendingBytes - pendingBytes % 4;
			for (int offset = 0; offset < usableBytes; offset += 4) {
				short left = (short) ((pending[offset] & 0xFF) |
						((pending[offset + 1] & 0xFF) << 8));
				short right = (short) ((pending[offset + 2] & 0xFF) |
						((pending[offset + 3] & 0xFF) << 8));
				if (outputChannels == 1) {
					block[blockFrames] = (left + right) / 65536.0f;
				} else {
					block[2 * blockFrames] = left / 32768.0f;
					block[2 * blockFrames + 1] = right / 32768.0f;
				}
				blockFrames++;
				if (blockFrames == framesPerBlock) {
					float[] completedBlock = block;
					handler.post(() -> {
						if (audioSource == AUDIO_SOURCE_USB) {
							recordBuffer = completedBlock;
							processAudio();
						}
					});
					block = new float[framesPerBlock * outputChannels];
					blockFrames = 0;
				}
			}
			pendingBytes -= usableBytes;
			if (pendingBytes > 0)
				System.arraycopy(pending, usableBytes, pending, 0, pendingBytes);
		}
	}

	private void stopUsbAudioCapture() {
		usbCaptureRunning = false;
		UsbIsoCapture capture = usbIsoCapture;
		Thread worker = usbCaptureThread;
		if (capture != null)
			capture.cancel();
		if (worker != null && worker != Thread.currentThread()) {
			try {
				worker.join(1500);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		if (worker != null && worker.isAlive()) {
			setStatus(R.string.usb_capture_stop_failed);
			return;
		}
		if (capture != null)
			capture.close();
		if (usbCaptureConnection != null) {
			if (usbCaptureInterface != null)
				usbCaptureConnection.releaseInterface(usbCaptureInterface);
			usbCaptureConnection.close();
		}
		usbIsoCapture = null;
		usbCaptureThread = null;
		usbCaptureConnection = null;
		usbCaptureInterface = null;
		usbCaptureEndpoint = null;
	}


	private void selectUsbHostAudioInput() {
		if (usbManager == null) {
			setStatus(R.string.usb_host_unavailable);
			return;
		}
		List<UsbDevice> devices = new ArrayList<>();
		for (UsbDevice device : usbManager.getDeviceList().values())
			if (isUsbAudioDevice(device))
				devices.add(device);

		if (devices.isEmpty()) {
			setStatus(R.string.usb_host_no_audio_devices);
			return;
		}
		CharSequence[] names = new CharSequence[devices.size()];
		for (int i = 0; i < devices.size(); ++i)
			names[i] = describeUsbHostDevice(devices.get(i));
		new AlertDialog.Builder(this)
				.setTitle(R.string.usb_host_select_device)
				.setItems(names, (dialog, which) -> {
					stopUsbAudioCapture();
					requestUsbHostPermission(devices.get(which), true);
				})
				.setNegativeButton(R.string.close, null)
				.show();
	}

	private UsbInterface findUsbAudioStreamingInterface(UsbDevice device) {
		for (int i = 0; i < device.getInterfaceCount(); ++i) {
			UsbInterface intf = device.getInterface(i);
			if (intf.getInterfaceClass() != UsbConstants.USB_CLASS_AUDIO ||
					intf.getInterfaceSubclass() != 0x02 ||
					intf.getAlternateSetting() != 1)
				continue;
			for (int endpointIndex = 0; endpointIndex < intf.getEndpointCount(); ++endpointIndex) {
				UsbEndpoint endpoint = intf.getEndpoint(endpointIndex);
				if (endpoint.getDirection() == UsbConstants.USB_DIR_IN &&
						endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_ISOC)
					return intf;
			}
		}
		return null;
	}

	private UsbEndpoint findIsochronousInputEndpoint(UsbInterface intf) {
		for (int i = 0; i < intf.getEndpointCount(); ++i) {
			UsbEndpoint endpoint = intf.getEndpoint(i);
			if (endpoint.getDirection() == UsbConstants.USB_DIR_IN &&
					endpoint.getType() == UsbConstants.USB_ENDPOINT_XFER_ISOC)
				return endpoint;
		}
		return null;
	}

	private void startUsbAudioCapture(UsbDevice device) {
		stopUsbAudioCapture();
		closeAudioFile();
		if (playbackCapture)
			stopCapture();
		if (audioRecord != null)
			releaseAudioRecord();

		// The first implementation targets the exact UAC1 PCM layout reported by this adapter.
		if (device.getVendorId() != 0x0C76 || device.getProductId() != 0x161E) {
			setStatus(R.string.usb_capture_unsupported);
			return;
		}

		UsbInterface streamInterface = findUsbAudioStreamingInterface(device);
		UsbEndpoint endpoint = streamInterface == null ? null :
				findIsochronousInputEndpoint(streamInterface);
		if (streamInterface == null || endpoint == null || endpoint.getMaxPacketSize() < 4) {
			setStatus(R.string.usb_capture_unsupported);
			return;
		}

		UsbDeviceConnection connection = usbManager.openDevice(device);
		if (connection == null) {
			setStatus(R.string.usb_capture_open_failed);
			return;
		}
		boolean claimed = false;
		UsbIsoCapture capture = null;
		try {
			claimed = connection.claimInterface(streamInterface, true);
			if (!claimed || !connection.setInterface(streamInterface)) {
				setStatus(R.string.usb_capture_interface_failed);
				connection.close();
				return;
			}

			// UAC1 endpoint sampling-frequency control: 48,000 Hz as a 24-bit little-endian value.
			byte[] sampleRate = new byte[] {(byte) 0x80, (byte) 0xBB, 0x00};
			int sampleRateResult = connection.controlTransfer(
					0x22, 0x01, 0x0100, endpoint.getAddress(), sampleRate, 3, 1000);
			if (sampleRateResult != 3) {
				setStatus(R.string.usb_capture_rate_failed);
				connection.releaseInterface(streamInterface);
				connection.close();
				return;
			}

			capture = new UsbIsoCapture();
			int maxPacketSize = endpoint.getMaxPacketSize() & 0x07FF;
			if (!capture.open(connection.getFileDescriptor(), endpoint.getAddress(),
					maxPacketSize, 8, 8)) {
				setStatus(R.string.usb_capture_start_failed);
				connection.releaseInterface(streamInterface);
				connection.close();
				return;
			}

			selectedUsbAudioDevice = device;
			usbHostVendorId = device.getVendorId();
			usbHostProductId = device.getProductId();
			usbCaptureConnection = connection;
			usbCaptureInterface = streamInterface;
			usbCaptureEndpoint = endpoint;
			usbIsoCapture = capture;
			audioSource = AUDIO_SOURCE_USB;
			playbackCapture = false;
			recordRate = 48000;
			updateAudioSourceMenu();
			updateRecordRateMenu();
			int frameCount = recordRate / 50;
			int outputChannels = recordChannel == 0 ? 1 : 2;
			recordBuffer = new float[frameCount * outputChannels];
			shortBuffer = null;
			channelSelect = recordChannel;
			decoder = new Decoder(scopeBuffer, imageBuffer, getString(R.string.raw_mode), recordRate);
			decoder.setMode(currentMode);
			stft = new ShortTimeFourierTransform(recordRate / binWidthHz, 3);

			usbCaptureRunning = true;
			final UsbIsoCapture activeCapture = capture;
			usbCaptureThread = new Thread(() -> runUsbAudioCapture(activeCapture),
					"Robot36UsbCapture");
			usbCaptureThread.start();
			setStatus(R.string.usb_capture_listening);
		} catch (RuntimeException | LinkageError e) {
			if (capture != null)
				capture.close();
			if (claimed)
				connection.releaseInterface(streamInterface);
			connection.close();
			setStatus(getString(R.string.usb_capture_start_failed) + ": " + e.getMessage());
		}
	}

	private void runUsbAudioCapture(UsbIsoCapture capture) {
		byte[] transfer = new byte[1600];
		byte[] pending = new byte[1604];
		int pendingBytes = 0;
		final int framesPerBlock = 48000 / 50;
		final int outputChannels = recordChannel == 0 ? 1 : 2;
		float[] block = new float[framesPerBlock * outputChannels];
		int blockFrames = 0;

		while (usbCaptureRunning) {
			int count = capture.read(transfer);
			if (count < 0) {
				if (usbCaptureRunning) {
					usbCaptureRunning = false;
					handler.post(() -> {
						stopUsbAudioCapture();
						if (audioSource == AUDIO_SOURCE_USB)
							setStatus(R.string.usb_capture_disconnected);
					});
				}
				return;
			}
			if (count == 0)
				continue;
			if (pendingBytes + count > pending.length) {
				pendingBytes = 0;
				continue;
			}
			System.arraycopy(transfer, 0, pending, pendingBytes, count);
			pendingBytes += count;
			int usableBytes = pendingBytes - pendingBytes % 4;
			for (int offset = 0; offset < usableBytes; offset += 4) {
				short left = (short) ((pending[offset] & 0xFF) |
						((pending[offset + 1] & 0xFF) << 8));
				short right = (short) ((pending[offset + 2] & 0xFF) |
						((pending[offset + 3] & 0xFF) << 8));
				if (outputChannels == 1) {
					block[blockFrames] = (left + right) / 65536.0f;
				} else {
					block[2 * blockFrames] = left / 32768.0f;
					block[2 * blockFrames + 1] = right / 32768.0f;
				}
				blockFrames++;
				if (blockFrames == framesPerBlock) {
					float[] completedBlock = block;
					handler.post(() -> {
						if (audioSource == AUDIO_SOURCE_USB) {
							recordBuffer = completedBlock;
							processAudio();
						}
					});
					block = new float[framesPerBlock * outputChannels];
					blockFrames = 0;
				}
			}
			pendingBytes -= usableBytes;
			if (pendingBytes > 0)
				System.arraycopy(pending, usableBytes, pending, 0, pendingBytes);
		}
	}

	private void stopUsbAudioCapture() {
		usbCaptureRunning = false;
		UsbIsoCapture capture = usbIsoCapture;
		Thread worker = usbCaptureThread;
		if (capture != null)
			capture.cancel();
		if (worker != null && worker != Thread.currentThread()) {
			try {
				worker.join(1500);
			} catch (InterruptedException e) {
				Thread.currentThread().interrupt();
			}
		}
		if (worker != null && worker.isAlive()) {
			setStatus(R.string.usb_capture_stop_failed);
			return;
		}
		if (capture != null)
			capture.close();
		if (usbCaptureConnection != null) {
			if (usbCaptureInterface != null)
				usbCaptureConnection.releaseInterface(usbCaptureInterface);
			usbCaptureConnection.close();
		}
		usbIsoCapture = null;
		usbCaptureThread = null;
		usbCaptureConnection = null;
		usbCaptureInterface = null;
		usbCaptureEndpoint = null;
	}

	private String usbEndpointTypeName(int type) {
		switch (type) {
			case UsbConstants.USB_ENDPOINT_XFER_ISOC:
				return "isochronous";
			case UsbConstants.USB_ENDPOINT_XFER_BULK:
				return "bulk";
			case UsbConstants.USB_ENDPOINT_XFER_INT:
				return "interrupt";
			default:
				return "control";
		}
	}

	private void showUsbHostDeviceReport(UsbDevice device) {
		UsbDeviceConnection connection = null;
		StringBuilder report = new StringBuilder();
		report.append(describeUsbHostDevice(device)).append('\n');
		report.append(String.format(Locale.US,
				"USB class %02X, subclass %02X, protocol %02X\n",
				device.getDeviceClass(), device.getDeviceSubclass(), device.getDeviceProtocol()));
		report.append("Device name: ").append(device.getDeviceName()).append('\n');
		try {
			CharSequence manufacturer = device.getManufacturerName();
			if (manufacturer != null) report.append("Manufacturer: ").append(manufacturer).append('\n');
		} catch (SecurityException ignored) {
		}
		try {
			connection = usbManager.openDevice(device);
			if (connection == null) {
				report.append("\nCould not open the USB device.");
			} else {
				try {
					String serial = connection.getSerial();
					if (serial != null && !serial.isEmpty())
						report.append("Serial: ").append(serial).append('\n');
				} catch (Exception ignored) {
				}
			}
		} catch (Exception e) {
			report.append("\nOpen error: ").append(e.getClass().getSimpleName())
					.append(": ").append(e.getMessage());
		}

		for (int i = 0; i < device.getInterfaceCount(); ++i) {
			UsbInterface usbInterface = device.getInterface(i);
			report.append(String.format(Locale.US,
					"\nInterface %d: id=%d alt=%d class=%02X subclass=%02X protocol=%02X\n",
					i, usbInterface.getId(), usbInterface.getAlternateSetting(),
					usbInterface.getInterfaceClass(), usbInterface.getInterfaceSubclass(),
					usbInterface.getInterfaceProtocol()));
			for (int j = 0; j < usbInterface.getEndpointCount(); ++j) {
				UsbEndpoint endpoint = usbInterface.getEndpoint(j);
				report.append(String.format(Locale.US,
						"  EP %02X %s %s maxPacket=%d interval=%d\n",
						endpoint.getAddress(),
					endpoint.getDirection() == UsbConstants.USB_DIR_IN ? "IN" : "OUT",
						usbEndpointTypeName(endpoint.getType()),
						endpoint.getMaxPacketSize(), endpoint.getInterval()));
			}
		}

		if (connection != null) {
			byte[] descriptors = null;
			try {
				descriptors = connection.getRawDescriptors();
			} catch (Exception e) {
				report.append("\nDescriptor read error: ").append(e.getMessage());
			}
			if (descriptors != null) {
				report.append("\nRaw descriptors (").append(descriptors.length).append(" bytes):\n");
				int limit = Math.min(descriptors.length, 1024);
				for (int offset = 0; offset < limit; offset += 16) {
					report.append(String.format(Locale.US, "%04X: ", offset));
					int end = Math.min(offset + 16, limit);
					for (int k = offset; k < end; ++k)
						report.append(String.format(Locale.US, "%02X ", descriptors[k] & 0xFF));
					report.append('\n');
				}
				if (descriptors.length > limit)
					report.append("... truncated ...\n");
			}
			connection.close();
		}
		report.append("\nThis is a descriptor probe only. Direct USB audio streaming is not enabled in this build.");
		showUsbHostReport(getString(R.string.usb_host_report_title), report.toString());
	}

	private void showUsbHostReport(String title, String report) {
		TextView text = new TextView(this);
		int padding = (int) (16 * getResources().getDisplayMetrics().density);
		text.setPadding(padding, padding, padding, padding);
		text.setText(report);
		text.setTextIsSelectable(true);
		ScrollView scroll = new ScrollView(this);
		scroll.addView(text);
		new AlertDialog.Builder(this)
				.setTitle(title)
				.setView(scroll)
				.setPositiveButton(R.string.usb_host_copy_report, (dialog, which) -> {
					ClipboardManager clipboard = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
					if (clipboard != null)
						clipboard.setPrimaryClip(ClipData.newPlainText("USB audio report", report));
				})
				.setNegativeButton(R.string.close, null)
				.show();
	}
	private final ExecutorService storeExecutor = Executors.newSingleThreadExecutor();
	private final int binWidthHz = 10;
	private final int[] freqMarkers = { 1100, 1300, 1500, 2300 };

	private void setStatus(int id) {
		setTitle(id);
	}

	private void setStatus(String str) {
		setTitle(str);
	}

	private void setMode(String name) {
		int icon;
		if (name.equals(getString(R.string.auto_mode)))
			icon = R.drawable.baseline_auto_mode_24;
		else
			icon = R.drawable.baseline_lock_24;
		menu.findItem(R.id.action_toggle_mode).setIcon(icon);
		currentMode = name;
		if (decoder != null)
			decoder.setMode(currentMode);
	}

	private void setMode(int id) {
		setMode(getString(id));
	}

	private void autoMode() {
		setMode(R.string.auto_mode);
	}

	private void toggleMode() {
		if (decoder == null || currentMode != null && !currentMode.equals(getString(R.string.auto_mode)))
			autoMode();
		else
			setMode(decoder.currentMode.getName());
	}

	private final AudioRecord.OnRecordPositionUpdateListener recordListener = new AudioRecord.OnRecordPositionUpdateListener() {
		@Override
		public void onMarkerReached(AudioRecord ignore) {
		}

		@Override
		public void onPeriodicNotification(AudioRecord audioRecord) {
			if (audioRecord != MainActivity.this.audioRecord)
				return;
			// Playback capture stops delivering audio when sharing ends: never wait for it.
			int mode = recordCapturing ? AudioRecord.READ_NON_BLOCKING : AudioRecord.READ_BLOCKING;
			int count;
			if (shortBuffer == null) {
				count = audioRecord.read(recordBuffer, 0, recordBuffer.length, mode);
			} else {
				count = audioRecord.read(shortBuffer, 0, shortBuffer.length, mode);
				for (int i = 0; i < shortBuffer.length; ++i)
					recordBuffer[i] = .000030517578125f * shortBuffer[i];
			}
			if (count < recordBuffer.length)
				return;
			processAudio();
		}
	};

	private void processAudio() {
		processPeakMeter();
		if (showSpectrogram)
			processSpectrogram();
		boolean newLines = decoder.process(recordBuffer, channelSelect);
		if (!showSpectrogram)
			processFreqPlot();
		if (newLines) {
			processScope();
			processImage();
			setStatus(decoder.currentMode.getName());
		}
	}

	private void processPeakMeter() {
		float max = 0;
		for (float v : recordBuffer)
			max = Math.max(max, Math.abs(v));
		int pixels = peakMeterBuffer.height;
		int peak = pixels;
		if (max > 0)
			peak = (int) Math.round(Math.min(Math.max(-Math.PI * Math.log(max), 0), pixels));
		Arrays.fill(peakMeterBuffer.pixels, 0, peak, thinColor);
		Arrays.fill(peakMeterBuffer.pixels, peak, pixels, tintColor);
		peakMeterBitmap.setPixels(peakMeterBuffer.pixels, 0, peakMeterBuffer.width, 0, 0, peakMeterBuffer.width, peakMeterBuffer.height);
		peakMeterView.invalidate();
	}

	private double clamp(double x) {
		return Math.min(Math.max(x, 0), 1);
	}

	private int argb(double a, double r, double g, double b) {
		a = clamp(a);
		r = clamp(r);
		g = clamp(g);
		b = clamp(b);
		r *= a;
		g *= a;
		b *= a;
		r = Math.sqrt(r);
		g = Math.sqrt(g);
		b = Math.sqrt(b);
		int A = (int) Math.rint(255 * a);
		int R = (int) Math.rint(255 * r);
		int G = (int) Math.rint(255 * g);
		int B = (int) Math.rint(255 * b);
		return (A << 24) | (R << 16) | (G << 8) | B;
	}

	private int rainbow(double v) {
		v = clamp(v);
		double t = 4 * v - 2;
		return argb(4 * v, t, 1 - Math.abs(t), -t);
	}

	private void processSpectrogram() {
		boolean process = false;
		int channels = channelSelect > 0 ? 2 : 1;
		for (int j = 0; j < recordBuffer.length / channels; ++j) {
			switch (channelSelect) {
				case 1:
					input.set(recordBuffer[2 * j]);
					break;
				case 2:
					input.set(recordBuffer[2 * j + 1]);
					break;
				case 3:
					input.set(0.5f * (recordBuffer[2 * j] + recordBuffer[2 * j + 1]));
					break;
				case 4:
					input.set(recordBuffer[2 * j], recordBuffer[2 * j + 1]);
					break;
				default:
					input.set(recordBuffer[j]);
			}
			if (stft.push(input)) {
				process = true;
				int stride = waterfallPlotBuffer.width;
				waterfallPlotBuffer.line = (waterfallPlotBuffer.line + waterfallPlotBuffer.height / 2 - 1) % (waterfallPlotBuffer.height / 2);
				int line = stride * waterfallPlotBuffer.line;
				double lowest = Math.log(1e-9);
				double highest = Math.log(1);
				double range = highest - lowest;
				int minFreq = 140;
				int minBin = minFreq / binWidthHz;
				for (int i = 0; i < stride; ++i)
					waterfallPlotBuffer.pixels[line + i] = rainbow((Math.log(stft.power[i + minBin]) - lowest) / range);
				for (int freq : freqMarkers)
					waterfallPlotBuffer.pixels[line + (freq - minFreq) / binWidthHz] = fgColor;
				System.arraycopy(waterfallPlotBuffer.pixels, line, waterfallPlotBuffer.pixels, line + stride * (waterfallPlotBuffer.height / 2), stride);
			}
		}
		if (process) {
			int width = waterfallPlotBitmap.getWidth();
			int height = waterfallPlotBitmap.getHeight();
			int stride = waterfallPlotBuffer.width;
			int offset = stride * waterfallPlotBuffer.line;
			waterfallPlotBitmap.setPixels(waterfallPlotBuffer.pixels, offset, stride, 0, 0, width, height);
			waterfallPlotView.invalidate();
		}
	}

	private void processFreqPlot() {
		int width = waterfallPlotBitmap.getWidth();
		int height = waterfallPlotBitmap.getHeight();
		int stride = waterfallPlotBuffer.width;
		waterfallPlotBuffer.line = (waterfallPlotBuffer.line + waterfallPlotBuffer.height / 2 - 1) % (waterfallPlotBuffer.height / 2);
		int line = stride * waterfallPlotBuffer.line;
		int channels = channelSelect > 0 ? 2 : 1;
		int samples = recordBuffer.length / channels;
		int spread = 2;
		Arrays.fill(waterfallPlotBuffer.pixels, line, line + stride, 0);
		for (int i = 0; i < samples; ++i) {
			int x = Math.round((recordBuffer[i] + 2.5f) * 0.25f * stride);
			if (x >= spread && x < stride - spread)
				for (int j = -spread; j <= spread; ++j)
					waterfallPlotBuffer.pixels[line + x + j] += 1 + spread * spread - j * j;
		}
		int factor = 960 / samples;
		for (int i = 0; i < stride; ++i)
			waterfallPlotBuffer.pixels[line + i] = 0x00FFFFFF & fgColor | Math.min(factor * waterfallPlotBuffer.pixels[line + i], 255) << 24;
		System.arraycopy(waterfallPlotBuffer.pixels, line, waterfallPlotBuffer.pixels, line + stride * (waterfallPlotBuffer.height / 2), stride);
		int offset = stride * waterfallPlotBuffer.line;
		waterfallPlotBitmap.setPixels(waterfallPlotBuffer.pixels, offset, stride, 0, 0, width, height);
		waterfallPlotView.invalidate();
	}

	private void processScope() {
		int width = scopeBitmap.getWidth();
		int height = scopeBitmap.getHeight();
		int stride = scopeBuffer.width;
		int offset = stride * (scopeBuffer.line + scopeBuffer.height / 2 - height);
		scopeBitmap.setPixels(scopeBuffer.pixels, offset, stride, 0, 0, width, height);
		scopeView.invalidate();
	}

	private void processImage() {
		if (imageBuffer.line < imageBuffer.height)
			return;
		imageBuffer.line = -1;
		if (autoSave)
			storeBitmap(Bitmap.createBitmap(imageBuffer.pixels, imageBuffer.width, imageBuffer.height, Bitmap.Config.ARGB_8888));
	}

	private void initAudioRecord() {
		// Direct USB capture has its own isochronous input pipeline.
		if (audioSource == AUDIO_SOURCE_USB) {
			if (audioRecord != null)
				releaseAudioRecord();
			return;
		}
		// Audio settings take effect once the audio file has ended.
		if (fileReader != null)
			return;
		AudioDeviceInfo usbDevice = audioSource == AUDIO_SOURCE_USB ? findUsbInputDevice() : null;
		if (audioSource == AUDIO_SOURCE_USB && usbDevice == null) {
			if (audioRecord != null)
				releaseAudioRecord();
			activeUsbDeviceId = -1;
			setStatus(R.string.usb_audio_not_found);
			return;
		}
		int effectiveAudioSource = audioSource == AUDIO_SOURCE_USB ? MediaRecorder.AudioSource.MIC : audioSource;
		boolean rateChanged = true;
		if (audioRecord != null) {
			rateChanged = audioRecord.getSampleRate() != recordRate;
			boolean channelChanged = audioRecord.getChannelCount() != (recordChannel == 0 ? 1 : 2);
			boolean sourceChanged = audioRecord.getAudioSource() != effectiveAudioSource ||
					recordCapturing != playbackCapture ||
					(activeUsbDeviceId != (usbDevice == null ? -1 : usbDevice.getId()));
			boolean formatChanged = audioRecord.getAudioFormat() != audioFormat;
			if (!rateChanged && !channelChanged && !sourceChanged && !formatChanged)
				return;
			releaseAudioRecord();
		}
		int channelConfig = AudioFormat.CHANNEL_IN_MONO;
		int channelCount = 1;
		if (recordChannel != 0) {
			channelCount = 2;
			channelConfig = AudioFormat.CHANNEL_IN_STEREO;
		}
		int sampleSize = audioFormat == AudioFormat.ENCODING_PCM_FLOAT ? 4 : 2;
		int frameSize = sampleSize * channelCount;
		int readsPerSecond = 50;
		int bufferSize = Integer.highestOneBit(recordRate) * frameSize;
		int frameCount = recordRate / readsPerSecond;
		int bufferCount = frameCount * channelCount;
		recordBuffer = new float[bufferCount];
		channelSelect = recordChannel;
		shortBuffer = audioFormat == AudioFormat.ENCODING_PCM_FLOAT ? null : new short[bufferCount];
		try {
			if (playbackCapture && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
				audioRecord = createCaptureRecord(channelConfig, bufferSize);
			} else {
				audioRecord = new AudioRecord(effectiveAudioSource, recordRate, channelConfig, audioFormat, bufferSize);
				if (usbDevice != null && !audioRecord.setPreferredDevice(usbDevice)) {
					audioRecord.release();
					audioRecord = null;
					activeUsbDeviceId = -1;
					setStatus(R.string.usb_audio_route_failed);
					return;
				}
				activeUsbDeviceId = usbDevice == null ? -1 : usbDevice.getId();
			}
			recordCapturing = playbackCapture;
			if (audioRecord.getState() == AudioRecord.STATE_INITIALIZED) {
				audioRecord.setRecordPositionUpdateListener(recordListener);
				audioRecord.setPositionNotificationPeriod(frameCount);
				if (rateChanged) {
					decoder = new Decoder(scopeBuffer, imageBuffer, getString(R.string.raw_mode), recordRate);
					decoder.setMode(currentMode);
					stft = new ShortTimeFourierTransform(recordRate / binWidthHz, 3);
				}
				startListening();
			} else {
				audioRecord.release();
				audioRecord = null;
				setStatus(R.string.audio_init_failed);
			}
		} catch (IllegalArgumentException | UnsupportedOperationException e) {
			setStatus(R.string.audio_setup_failed);
		} catch (SecurityException e) {
			setStatus(R.string.audio_permission_denied);
		}
	}

	private final ActivityResultLauncher<String[]> filePicker = registerForActivityResult(
			new ActivityResultContracts.OpenDocument(), this::openAudioFile);

	// Keeps the playback buffer full, so playback starts on all devices and rides out short UI stalls.
	private final Runnable playStep = new Runnable() {
		@Override
		public void run() {
			int frameCount = recordBuffer.length / fileReader.getChannels();
			long capacity = audioTrack.getBufferCapacityInFrames();
			while (fileFramesQueued - Integer.toUnsignedLong(audioTrack.getPlaybackHeadPosition()) + frameCount <= capacity) {
				playAudioFileBlock();
				if (fileReader == null)
					return;
			}
			handler.postDelayed(this, 20);
		}
	};

	// Decodes without playback, giving the UI a chance to update between steps.
	private final Runnable turboStep = new Runnable() {
		@Override
		public void run() {
			long deadline = System.nanoTime() + 20_000_000L;
			while (System.nanoTime() < deadline) {
				playAudioFileBlock();
				if (fileReader == null)
					return;
			}
			handler.post(this);
		}
	};

	private void openAudioFile(Uri uri) {
		if (uri == null)
			return;
		PcmFileReader reader;
		try {
			AudioFileReaders.Type type = AudioFileReaders.detect(this, uri);
			reader = AudioFileReaders.open(this, uri, type);
			if (type == AudioFileReaders.Type.MP3)
				showToast(R.string.audio_file_lossy_notice);
		} catch (IOException | RuntimeException e) {
			showToast(R.string.audio_file_error);
			return;
		}
		startAudioFile(reader, turboRequested);
	}

	private void startAudioFile(PcmFileReader reader, boolean turbo) {
		int rate = reader.getSampleRate();
		int channels = reader.getChannels();
		int frameCount = rate / 50;
		int mask = channels == 1 ? AudioFormat.CHANNEL_OUT_MONO : AudioFormat.CHANNEL_OUT_STEREO;
		int bufferSize = Math.max(8 * frameCount * channels * 4, AudioTrack.getMinBufferSize(rate, mask, AudioFormat.ENCODING_PCM_FLOAT));
		AudioTrack track = null;
		if (!turbo) {
			try {
				track = new AudioTrack.Builder()
						.setAudioAttributes(new AudioAttributes.Builder()
								.setUsage(AudioAttributes.USAGE_MEDIA)
								.setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
								.build())
						.setAudioFormat(new AudioFormat.Builder()
								.setSampleRate(rate)
								.setChannelMask(mask)
								.setEncoding(AudioFormat.ENCODING_PCM_FLOAT)
								.build())
						.setTransferMode(AudioTrack.MODE_STREAM)
						.setBufferSizeInBytes(bufferSize)
						.build();
			} catch (IllegalArgumentException | UnsupportedOperationException e) {
				closeReader(reader);
				showToast(R.string.audio_file_error);
				return;
			}
		}
		closeAudioFile();
		fileReader = reader;
		audioTrack = track;
		if (playbackCapture)
			stopCapture();
		if (audioRecord != null)
			releaseAudioRecord();
		// A mono file has no channels to select, stereo files are mixed down by default.
		channelSelect = channels == 1 ? 0 : recordChannel == 0 ? 3 : recordChannel;
		recordBuffer = new float[frameCount * channels];
		decoder = new Decoder(scopeBuffer, imageBuffer, getString(R.string.raw_mode), rate);
		decoder.setMode(currentMode);
		stft = new ShortTimeFourierTransform(rate / binWidthHz, 3);
		updateAudioSourceMenu();
		if (turbo) {
			setStatus(R.string.audio_file_decoding);
			handler.post(turboStep);
			return;
		}
		setStatus(R.string.audio_file_playing);
		fileFramesQueued = 0;
		track.play();
		handler.post(playStep);
	}

	// Closes the file when it ends or fails.
	private void playAudioFileBlock() {
		int frames;
		try {
			frames = fileReader.read(recordBuffer);
		} catch (IOException | RuntimeException e) {
			stopAudioFile();
			showToast(R.string.audio_file_error);
			return;
		}
		if (frames == 0) {
			// Let the decoder complete the last image, as if reception continued.
			if (decoder.finish(channelSelect)) {
				processScope();
				processImage();
			}
			stopAudioFile();
			showToast(R.string.audio_file_completed);
			return;
		}
		Arrays.fill(recordBuffer, frames * fileReader.getChannels(), recordBuffer.length, 0);
		// Write before decoding, as the decoder modifies the buffer.
		if (audioTrack != null) {
			audioTrack.write(recordBuffer, 0, recordBuffer.length, AudioTrack.WRITE_NON_BLOCKING);
			fileFramesQueued += recordBuffer.length / fileReader.getChannels();
		}
		processAudio();
	}

	private void closeReader(PcmFileReader reader) {
		try {
			reader.close();
		} catch (IOException ignored) {
		}
	}

	private void closeAudioFile() {
		handler.removeCallbacks(playStep);
		handler.removeCallbacks(turboStep);
		if (audioTrack != null) {
			audioTrack.release();
			audioTrack = null;
		}
		if (fileReader != null) {
			closeReader(fileReader);
			fileReader = null;
		}
	}

	private void stopAudioFile() {
		closeAudioFile();
		updateAudioSourceMenu();
		initAudioRecord();
	}

	@RequiresApi(api = Build.VERSION_CODES.Q)
	@RequiresPermission(Manifest.permission.RECORD_AUDIO)
	private AudioRecord createCaptureRecord(int channelConfig, int bufferSize) {
		AudioPlaybackCaptureConfiguration config = new AudioPlaybackCaptureConfiguration.Builder(projection)
				.addMatchingUsage(AudioAttributes.USAGE_MEDIA)
				.addMatchingUsage(AudioAttributes.USAGE_GAME)
				.addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
				.build();
		AudioFormat format = new AudioFormat.Builder()
				.setSampleRate(recordRate)
				.setChannelMask(channelConfig)
				.setEncoding(audioFormat)
				.build();
		return new AudioRecord.Builder()
				.setAudioFormat(format)
				.setBufferSizeInBytes(bufferSize)
				.setAudioPlaybackCaptureConfig(config)
				.build();
	}

	private final ActivityResultLauncher<Intent> capturePermission = registerForActivityResult(
			new ActivityResultContracts.StartActivityForResult(), result -> {
				if (result.getResultCode() == RESULT_OK && result.getData() != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q)
					startCapture(result.getResultCode(), result.getData());
				else
					setStatus(R.string.capture_permission_denied);
			});

	private void requestPlaybackCapture() {
		if (playbackCapture || Build.VERSION.SDK_INT < Build.VERSION_CODES.Q)
			return;
		MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
		capturePermission.launch(manager.createScreenCaptureIntent());
	}

	@RequiresApi(api = Build.VERSION_CODES.Q)
	private void startCapture(int resultCode, Intent data) {
		captureConnection = new ServiceConnection() {
			@Override
			public void onServiceConnected(ComponentName name, IBinder binder) {
				if (captureConnection != this)
					return;
				try {
					AudioCaptureService service = ((AudioCaptureService.LocalBinder) binder).getService();
					projection = service.startCapture(resultCode, data, MainActivity.this::stopCapture);
				} catch (RuntimeException e) {
					stopCapture();
					setStatus(R.string.capture_error);
					return;
				}
				closeAudioFile();
				playbackCapture = true;
				updateAudioSourceMenu();
				initAudioRecord();
			}

			@Override
			public void onServiceDisconnected(ComponentName name) {
				if (captureConnection == this)
					stopCapture();
			}
		};
		if (!bindService(new Intent(this, AudioCaptureService.class), captureConnection, Context.BIND_AUTO_CREATE)) {
			unbindService(captureConnection);
			captureConnection = null;
			setStatus(R.string.capture_error);
		}
	}

	private void stopCapture() {
		ServiceConnection connection = captureConnection;
		captureConnection = null;
		if (connection != null)
			unbindService(connection);
		if (playbackCapture) {
			playbackCapture = false;
			updateAudioSourceMenu();
			initAudioRecord();
		}
		projection = null;
	}

	private void startListening() {
		if (audioSource == AUDIO_SOURCE_USB)
			return;
		AudioRecord record = audioRecord;
		if (record == null)
			return;
		try {
			// initAudioRecord() can start capture before onResume() runs.
			// Do not start the same AudioRecord twice during that lifecycle transition.
			if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING)
				return;
			record.startRecording();
			if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING) {
				int mode = recordCapturing ? AudioRecord.READ_NON_BLOCKING : AudioRecord.READ_BLOCKING;
				if (shortBuffer == null)
					record.read(recordBuffer, 0, recordBuffer.length, mode);
				else
					record.read(shortBuffer, 0, recordBuffer.length, mode);
				setStatus(R.string.listening);
			} else {
				AudioDeviceInfo routedDevice = record.getRoutedDevice();
				StringBuilder details = new StringBuilder(getString(R.string.audio_recording_error));
				details.append(" (AudioRecord state ").append(record.getState())
						.append(", recording state ").append(record.getRecordingState());
				if (routedDevice != null)
					details.append(", routed to ").append(describeInputDevice(routedDevice));
				setStatus(details.append(')').toString());
			}
		} catch (IllegalStateException e) {
			setStatus(getString(R.string.audio_recording_error) + ": " + e.getMessage());
		}
	}

	private void releaseAudioRecord() {
		AudioRecord record = audioRecord;
		audioRecord = null;
		if (recordCapturing) {
			// Once sharing has ended, Android keeps retrying to restore a capture record
			// while holding its lock, so stopping it can block for many seconds.
			new Thread(record::release, "ReleaseCaptureRecord").start();
		} else {
			try {
				if (record.getRecordingState() == AudioRecord.RECORDSTATE_RECORDING)
					record.stop();
			} catch (IllegalStateException ignored) {
				// The input device may have disconnected while the recorder was active.
			}
			record.release();
		}
	}

	private void stopListening() {
		if (audioSource != AUDIO_SOURCE_USB && audioRecord != null)
			audioRecord.stop();
	}

	private void setRecordRate(int newSampleRate) {
		if (audioSource == AUDIO_SOURCE_USB) {
			recordRate = 48000;
			updateRecordRateMenu();
			setStatus(R.string.usb_capture_fixed_rate);
			return;
		}
		if (recordRate == newSampleRate)
			return;
		recordRate = newSampleRate;
		updateRecordRateMenu();
		initAudioRecord();
	}

	private void setRecordChannel(int newChannelSelect) {
		if (recordChannel == newChannelSelect)
			return;
		recordChannel = newChannelSelect;
		updateRecordChannelMenu();
		if (audioSource == AUDIO_SOURCE_USB && selectedUsbAudioDevice != null) {
			stopUsbAudioCapture();
			requestUsbHostPermission(selectedUsbAudioDevice, true);
		} else {
			initAudioRecord();
		}
	}

	private void setAudioSource(int newAudioSource) {
		if (newAudioSource == AUDIO_SOURCE_USB) {
			if (audioSource != AUDIO_SOURCE_USB) {
				stopUsbAudioCapture();
				audioSource = AUDIO_SOURCE_USB;
				closeAudioFile();
				if (playbackCapture)
					stopCapture();
				if (audioRecord != null)
					releaseAudioRecord();
				updateAudioSourceMenu();
			}
			selectUsbHostAudioInput();
			return;
		}
		if (audioSource == newAudioSource && !playbackCapture && fileReader == null)
			return;
		if (audioSource == AUDIO_SOURCE_USB)
			stopUsbAudioCapture();
		audioSource = newAudioSource;
		closeAudioFile();
		if (playbackCapture) {
			stopCapture();
		} else {
			updateAudioSourceMenu();
			initAudioRecord();
		}
	}

	private void setAudioFormat(int newAudioFormat) {
		if (audioFormat == newAudioFormat)
			return;
		audioFormat = newAudioFormat;
		updateAudioFormatMenu();
		initAudioRecord();
	}

	private void setShowSpectrogram(boolean newShowSpectrogram) {
		if (showSpectrogram == newShowSpectrogram)
			return;
		showSpectrogram = newShowSpectrogram;
		updateWaterfallPlotMenu();
	}

	private void updateWaterfallPlotMenu() {
		if (showSpectrogram)
			menu.findItem(R.id.action_show_spectrogram).setChecked(true);
		else
			menu.findItem(R.id.action_show_frequency_plot).setChecked(true);
	}

	private void setAutoSave(boolean newAutoSave) {
		if (autoSave == newAutoSave)
			return;
		autoSave = newAutoSave;
		updateAutoSaveMenu();
	}

	private void updateAutoSaveMenu() {
		if (autoSave)
			menu.findItem(R.id.action_enable_auto_save).setChecked(true);
		else
			menu.findItem(R.id.action_disable_auto_save).setChecked(true);
	}

	private void updateRecordRateMenu() {
		switch (recordRate) {
			case 8000:
				menu.findItem(R.id.action_set_record_rate_8000).setChecked(true);
				break;
			case 16000:
				menu.findItem(R.id.action_set_record_rate_16000).setChecked(true);
				break;
			case 32000:
				menu.findItem(R.id.action_set_record_rate_32000).setChecked(true);
				break;
			case 44100:
				menu.findItem(R.id.action_set_record_rate_44100).setChecked(true);
				break;
			case 48000:
				menu.findItem(R.id.action_set_record_rate_48000).setChecked(true);
				break;
		}
	}

	private void updateRecordChannelMenu() {
		switch (recordChannel) {
			case 0:
				menu.findItem(R.id.action_set_record_channel_default).setChecked(true);
				break;
			case 1:
				menu.findItem(R.id.action_set_record_channel_first).setChecked(true);
				break;
			case 2:
				menu.findItem(R.id.action_set_record_channel_second).setChecked(true);
				break;
			case 3:
				menu.findItem(R.id.action_set_record_channel_summation).setChecked(true);
				break;
			case 4:
				menu.findItem(R.id.action_set_record_channel_analytic).setChecked(true);
				break;
		}
	}

	private void updateAudioSourceMenu() {
		if (fileReader != null) {
			menu.findItem(audioTrack == null ? R.id.action_set_source_audio_file_turbo : R.id.action_set_source_audio_file).setChecked(true);
			return;
		}
		if (playbackCapture) {
			menu.findItem(R.id.action_set_source_playback_capture).setChecked(true);
			return;
		}
		switch (audioSource) {
			case MediaRecorder.AudioSource.DEFAULT:
				menu.findItem(R.id.action_set_source_default).setChecked(true);
				break;
			case MediaRecorder.AudioSource.MIC:
				menu.findItem(R.id.action_set_source_microphone).setChecked(true);
				break;
			case MediaRecorder.AudioSource.CAMCORDER:
				menu.findItem(R.id.action_set_source_camcorder).setChecked(true);
				break;
			case MediaRecorder.AudioSource.VOICE_RECOGNITION:
				menu.findItem(R.id.action_set_source_voice_recognition).setChecked(true);
				break;
			case MediaRecorder.AudioSource.UNPROCESSED:
				menu.findItem(R.id.action_set_source_unprocessed).setChecked(true);
				break;
			case AUDIO_SOURCE_USB:
				menu.findItem(R.id.action_set_source_usb_audio).setChecked(true);
				break;
		}
	}

	private void updateAudioFormatMenu() {
		menu.findItem(audioFormat == AudioFormat.ENCODING_PCM_FLOAT ? R.id.action_set_floating_point : R.id.action_set_fixed_point).setChecked(true);
	}

	private final int permissionID = 1;

	@Override
	public void onRequestPermissionsResult(int requestCode, @NonNull String[] permissions, @NonNull int[] grantResults) {
		super.onRequestPermissionsResult(requestCode, permissions, grantResults);
		if (requestCode != permissionID)
			return;
		for (int i = 0; i < permissions.length; ++i)
			if (permissions[i].equals(Manifest.permission.RECORD_AUDIO) && grantResults[i] == PackageManager.PERMISSION_GRANTED)
				initAudioRecord();
	}

	@Override
	protected void onSaveInstanceState(@NonNull Bundle state) {
		state.putInt("nightMode", AppCompatDelegate.getDefaultNightMode());
		state.putInt("recordRate", recordRate);
		state.putInt("recordChannel", recordChannel);
		state.putInt("audioSource", audioSource);
		state.putInt("usbDeviceId", usbDeviceId);
		state.putInt("usbHostVendorId", usbHostVendorId);
		state.putInt("usbHostProductId", usbHostProductId);
		state.putInt("audioFormat", audioFormat);
		state.putBoolean("autoSave", autoSave);
		state.putBoolean("showSpectrogram", showSpectrogram);
		state.putString("language", language);
		super.onSaveInstanceState(state);
	}

	private void storeSettings() {
		SharedPreferences pref = getPreferences(Context.MODE_PRIVATE);
		SharedPreferences.Editor edit = pref.edit();
		edit.putInt("nightMode", AppCompatDelegate.getDefaultNightMode());
		edit.putInt("recordRate", recordRate);
		edit.putInt("recordChannel", recordChannel);
		edit.putInt("audioSource", audioSource);
		edit.putInt("usbDeviceId", usbDeviceId);
		edit.putInt("usbHostVendorId", usbHostVendorId);
		edit.putInt("usbHostProductId", usbHostProductId);
		edit.putInt("audioFormat", audioFormat);
		edit.putBoolean("autoSave", autoSave);
		edit.putBoolean("showSpectrogram", showSpectrogram);
		edit.putString("language", language);
		edit.apply();
	}

	@Override
	protected void onCreate(Bundle state) {
		final int defaultSampleRate = 44100;
		final int defaultChannelSelect = 0;
		final int defaultAudioSource = MediaRecorder.AudioSource.MIC;
		final int defaultAudioFormat = AudioFormat.ENCODING_PCM_16BIT;
		final boolean defaultAutoSave = true;
		final boolean defaultShowSpectrogram = true;
		final String defaultLanguage = "system";
		if (state == null) {
			SharedPreferences pref = getPreferences(Context.MODE_PRIVATE);
			AppCompatDelegate.setDefaultNightMode(pref.getInt("nightMode", AppCompatDelegate.getDefaultNightMode()));
			recordRate = pref.getInt("recordRate", defaultSampleRate);
			recordChannel = pref.getInt("recordChannel", defaultChannelSelect);
			audioSource = pref.getInt("audioSource", defaultAudioSource);
			usbDeviceId = pref.getInt("usbDeviceId", -1);
			usbHostVendorId = pref.getInt("usbHostVendorId", -1);
			usbHostProductId = pref.getInt("usbHostProductId", -1);
			audioFormat = pref.getInt("audioFormat", defaultAudioFormat);
			autoSave = pref.getBoolean("autoSave", defaultAutoSave);
			showSpectrogram = pref.getBoolean("showSpectrogram", defaultShowSpectrogram);
			language = pref.getString("language", defaultLanguage);
		} else {
			AppCompatDelegate.setDefaultNightMode(state.getInt("nightMode", AppCompatDelegate.getDefaultNightMode()));
			recordRate = state.getInt("recordRate", defaultSampleRate);
			recordChannel = state.getInt("recordChannel", defaultChannelSelect);
			audioSource = state.getInt("audioSource", defaultAudioSource);
			usbDeviceId = state.getInt("usbDeviceId", -1);
			usbHostVendorId = state.getInt("usbHostVendorId", -1);
			usbHostProductId = state.getInt("usbHostProductId", -1);
			audioFormat = state.getInt("audioFormat", defaultAudioFormat);
			autoSave = state.getBoolean("autoSave", defaultAutoSave);
			showSpectrogram = state.getBoolean("showSpectrogram", defaultShowSpectrogram);
			language = state.getString("language", defaultLanguage);
		}
		super.onCreate(state);
		audioManager = getSystemService(AudioManager.class);
		usbManager = (UsbManager) getSystemService(Context.USB_SERVICE);
		IntentFilter usbFilter = new IntentFilter(ACTION_USB_PERMISSION);
		usbFilter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
		usbFilter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
		if (Build.VERSION.SDK_INT >= 33)
			registerReceiver(usbReceiver, usbFilter, Context.RECEIVER_NOT_EXPORTED);
		else
			registerReceiver(usbReceiver, usbFilter);
		usbReceiverRegistered = true;
		setLanguage(language);
		Configuration config = getResources().getConfiguration();
		EdgeToEdge.enable(this);
		setContentView(config.orientation == Configuration.ORIENTATION_LANDSCAPE ? R.layout.activity_main_land : R.layout.activity_main);
		handleInsets();
		fgColor = getColor(R.color.fg);
		thinColor = getColor(R.color.thin);
		tintColor = getColor(R.color.tint);
		scopeBuffer = new PixelBuffer(640, 2 * 1280);
		waterfallPlotBuffer = new PixelBuffer(256, 2 * 256);
		peakMeterBuffer = new PixelBuffer(1, 16);
		imageBuffer = new PixelBuffer(800, 616);
		input = new Complex();
		createScope(config);
		createWaterfallPlot(config);
		createPeakMeter();
		if (audioManager != null)
			audioManager.registerAudioDeviceCallback(audioDeviceCallback, handler);
		List<String> permissions = new ArrayList<>();
		if (ContextCompat.checkSelfPermission(this, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
			permissions.add(Manifest.permission.RECORD_AUDIO);
			setStatus(R.string.audio_permission_denied);
		} else {
			initAudioRecord();
		}
		if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P && ContextCompat.checkSelfPermission(this, Manifest.permission.WRITE_EXTERNAL_STORAGE) != PackageManager.PERMISSION_GRANTED)
			permissions.add(Manifest.permission.WRITE_EXTERNAL_STORAGE);
		if (!permissions.isEmpty())
			ActivityCompat.requestPermissions(this, permissions.toArray(new String[0]), permissionID);
	}

	private void handleInsets() {
		ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main), (v, insets) -> {
			Insets systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars());
			v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom);
			return insets;
		});
	}

	@Override
	public boolean onCreateOptionsMenu(Menu menu) {
		getMenuInflater().inflate(R.menu.menu_main, menu);
		this.menu = menu;
		menu.findItem(R.id.action_set_source_playback_capture).setVisible(Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q);
		menu.findItem(R.id.action_set_source_usb_audio).setVisible(Build.VERSION.SDK_INT >= Build.VERSION_CODES.M);
		updateRecordRateMenu();
		updateRecordChannelMenu();
		updateAudioSourceMenu();
		updateAudioFormatMenu();
		updateWaterfallPlotMenu();
		updateAutoSaveMenu();
		return true;
	}

	@Override
	public boolean onOptionsItemSelected(MenuItem item) {
		int id = item.getItemId();
		if (id == R.id.action_store_scope) {
			storeScope();
			return true;
		}
		if (id == R.id.action_toggle_mode) {
			toggleMode();
			return true;
		}
		if (id == R.id.action_auto_mode) {
			autoMode();
			return true;
		}
		if (id == R.id.action_force_raw_mode) {
			setMode(R.string.raw_mode);
			return true;
		}
		if (id == R.id.action_force_robot36_color) {
			setMode(R.string.robot36_color);
			return true;
		}
		if (id == R.id.action_force_robot72_color) {
			setMode(R.string.robot72_color);
			return true;
		}
		if (id == R.id.action_force_pd50) {
			setMode(R.string.pd50);
			return true;
		}
		if (id == R.id.action_force_pd90) {
			setMode(R.string.pd90);
			return true;
		}
		if (id == R.id.action_force_pd120) {
			setMode(R.string.pd120);
			return true;
		}
		if (id == R.id.action_force_pd160) {
			setMode(R.string.pd160);
			return true;
		}
		if (id == R.id.action_force_pd180) {
			setMode(R.string.pd180);
			return true;
		}
		if (id == R.id.action_force_pd240) {
			setMode(R.string.pd240);
			return true;
		}
		if (id == R.id.action_force_pd290) {
			setMode(R.string.pd290);
			return true;
		}
		if (id == R.id.action_force_martin1) {
			setMode(R.string.martin1);
			return true;
		}
		if (id == R.id.action_force_martin2) {
			setMode(R.string.martin2);
			return true;
		}
		if (id == R.id.action_force_scottie1) {
			setMode(R.string.scottie1);
			return true;
		}
		if (id == R.id.action_force_scottie2) {
			setMode(R.string.scottie2);
			return true;
		}
		if (id == R.id.action_force_scottie_dx) {
			setMode(R.string.scottie_dx);
			return true;
		}
		if (id == R.id.action_force_wraase_sc2_180) {
			setMode(R.string.wraase_sc2_180);
			return true;
		}
		if (id == R.id.action_set_record_rate_8000) {
			setRecordRate(8000);
			return true;
		}
		if (id == R.id.action_set_record_rate_16000) {
			setRecordRate(16000);
			return true;
		}
		if (id == R.id.action_set_record_rate_32000) {
			setRecordRate(32000);
			return true;
		}
		if (id == R.id.action_set_record_rate_44100) {
			setRecordRate(44100);
			return true;
		}
		if (id == R.id.action_set_record_rate_48000) {
			setRecordRate(48000);
			return true;
		}
		if (id == R.id.action_set_record_channel_default) {
			setRecordChannel(0);
			return true;
		}
		if (id == R.id.action_set_record_channel_first) {
			setRecordChannel(1);
			return true;
		}
		if (id == R.id.action_set_record_channel_second) {
			setRecordChannel(2);
			return true;
		}
		if (id == R.id.action_set_record_channel_summation) {
			setRecordChannel(3);
			return true;
		}
		if (id == R.id.action_set_record_channel_analytic) {
			setRecordChannel(4);
			return true;
		}
		if (id == R.id.action_set_source_default) {
			setAudioSource(MediaRecorder.AudioSource.DEFAULT);
			return true;
		}
		if (id == R.id.action_set_source_microphone) {
			setAudioSource(MediaRecorder.AudioSource.MIC);
			return true;
		}
		if (id == R.id.action_set_source_camcorder) {
			setAudioSource(MediaRecorder.AudioSource.CAMCORDER);
			return true;
		}
		if (id == R.id.action_set_source_voice_recognition) {
			setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION);
			return true;
		}
		if (id == R.id.action_set_source_unprocessed) {
			setAudioSource(MediaRecorder.AudioSource.UNPROCESSED);
			return true;
		}
		if (id == R.id.action_set_source_usb_audio) {
			setAudioSource(AUDIO_SOURCE_USB);
			return true;
		}
		if (id == R.id.action_probe_usb_audio) {
			probeUsbAudioDevice();
			return true;
		}
		if (id == R.id.action_set_source_playback_capture) {
			requestPlaybackCapture();
			return true;
		}
		if (id == R.id.action_set_source_audio_file || id == R.id.action_set_source_audio_file_turbo) {
			turboRequested = id == R.id.action_set_source_audio_file_turbo;
			filePicker.launch(new String[] {"audio/*", "application/octet-stream"});
			return true;
		}
		if (id == R.id.action_set_floating_point) {
			setAudioFormat(AudioFormat.ENCODING_PCM_FLOAT);
			return true;
		}
		if (id == R.id.action_set_fixed_point) {
			setAudioFormat(AudioFormat.ENCODING_PCM_16BIT);
			return true;
		}
		if (id == R.id.action_show_spectrogram) {
			setShowSpectrogram(true);
			return true;
		}
		if (id == R.id.action_show_frequency_plot) {
			setShowSpectrogram(false);
			return true;
		}
		if (id == R.id.action_enable_auto_save) {
			setAutoSave(true);
			return true;
		}
		if (id == R.id.action_disable_auto_save) {
			setAutoSave(false);
			return true;
		}
		if (id == R.id.action_enable_night_mode) {
			AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_YES);
			return true;
		}
		if (id == R.id.action_disable_night_mode) {
			AppCompatDelegate.setDefaultNightMode(AppCompatDelegate.MODE_NIGHT_NO);
			return true;
		}
		if (id == R.id.action_privacy_policy) {
			showTextPage(getString(R.string.privacy_policy_text));
			return true;
		}
		if (id == R.id.action_about) {
			showTextPage(getString(R.string.about_text, getVersionString(), getString(R.string.disclaimer)));
			return true;
		}
		if (id == R.id.action_english) {
			setLanguage("en-US");
			return true;
		}
		if (id == R.id.action_simplified_chinese) {
			setLanguage("zh-CN");
			return true;
		}
		if (id == R.id.action_russian) {
			setLanguage("ru");
			return true;
		}
		if (id == R.id.action_german) {
			setLanguage("de");
			return true;
		}
		if (id == R.id.action_brazilian_portuguese) {
			setLanguage("pt-BR");
			return true;
		}
		if (id == R.id.action_polish) {
			setLanguage("pl");
			return true;
		}
		if (id == R.id.action_ukrainian) {
			setLanguage("uk");
			return true;
		}
		if (id == R.id.action_latin_american_spanish) {
			setLanguage("es-r419");
			return true;
		}
		if (id == R.id.action_french) {
			setLanguage("fr");
			return true;
		}
		return super.onOptionsItemSelected(item);
	}

	@Nullable
	private String getVersionString() {
		String version;
		try {
			PackageInfo packageInfo = getPackageManager().getPackageInfo(getPackageName(), 0);
			version = packageInfo.versionName;
		} catch (PackageManager.NameNotFoundException ignored) {
			version = "N/A";
		}
		return version;
	}

	private void setLanguage(String language) {
		this.language = language;
		if (!language.equals("system"))
			AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags(language));
	}

	private void storeScope() {
		int width = scopeBuffer.width;
		int height = scopeBuffer.height / 2;
		int stride = scopeBuffer.width;
		int offset = stride * scopeBuffer.line;
		storeBitmap(Bitmap.createBitmap(scopeBuffer.pixels, offset, stride, width, height, Bitmap.Config.ARGB_8888));
	}

	private void createScope(Configuration config) {
		int screenWidthDp = config.screenWidthDp;
		int screenHeightDp = config.screenHeightDp;
		int waterfallPlotHeightDp = 64;
		if (config.orientation == Configuration.ORIENTATION_LANDSCAPE)
			screenWidthDp /= 2;
		else
			screenHeightDp -= waterfallPlotHeightDp;
		int actionBarHeightDp = 64;
		screenHeightDp -= actionBarHeightDp;
		int width = scopeBuffer.width;
		int height = Math.min(Math.max((width * screenHeightDp) / screenWidthDp, 496), scopeBuffer.height / 2);
		scopeBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
		int stride = scopeBuffer.width;
		int offset = stride * (scopeBuffer.line + scopeBuffer.height / 2 - height);
		scopeBitmap.setPixels(scopeBuffer.pixels, offset, stride, 0, 0, width, height);
		scopeView = findViewById(R.id.scope);
		scopeView.setScaleType(ImageView.ScaleType.FIT_CENTER);
		scopeView.setImageBitmap(scopeBitmap);
	}

	private void createWaterfallPlot(Configuration config) {
		int width = waterfallPlotBuffer.width;
		int height = waterfallPlotBuffer.height / 2;
		if (config.orientation != Configuration.ORIENTATION_LANDSCAPE)
			height /= 4;
		waterfallPlotBitmap = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
		int stride = waterfallPlotBuffer.width;
		int offset = stride * waterfallPlotBuffer.line;
		waterfallPlotBitmap.setPixels(waterfallPlotBuffer.pixels, offset, stride, 0, 0, width, height);
		waterfallPlotView = findViewById(R.id.waterfall_plot);
		waterfallPlotView.setScaleType(ImageView.ScaleType.FIT_XY);
		waterfallPlotView.setImageBitmap(waterfallPlotBitmap);
	}

	private void createPeakMeter() {
		peakMeterBitmap = Bitmap.createBitmap(peakMeterBuffer.width, peakMeterBuffer.height, Bitmap.Config.ARGB_8888);
		peakMeterBitmap.setPixels(peakMeterBuffer.pixels, 0, peakMeterBuffer.width, 0, 0, peakMeterBuffer.width, peakMeterBuffer.height);
		peakMeterView = findViewById(R.id.peak_meter);
		peakMeterView.setScaleType(ImageView.ScaleType.FIT_XY);
		peakMeterView.setImageBitmap(peakMeterBitmap);
	}

	@Override
	public void onConfigurationChanged(@NonNull Configuration config) {
		super.onConfigurationChanged(config);
		setContentView(config.orientation == Configuration.ORIENTATION_LANDSCAPE ? R.layout.activity_main_land : R.layout.activity_main);
		handleInsets();
		createScope(config);
		createWaterfallPlot(config);
		createPeakMeter();
	}

	private void showTextPage(String message) {
		View view = LayoutInflater.from(this).inflate(R.layout.text_page, null);
		TextView text = view.findViewById(R.id.message);
		text.setText(Html.fromHtml(message, Html.FROM_HTML_MODE_LEGACY));
		text.setMovementMethod(LinkMovementMethod.getInstance());
		AlertDialog.Builder builder = new AlertDialog.Builder(this, R.style.Theme_AlertDialog);
		builder.setNeutralButton(R.string.close, null);
		builder.setView(view);
		builder.show();
	}

	// Compressing and writing a PNG takes long enough to stall decoding, so it runs in the background.
	void storeBitmap(Bitmap bitmap) {
		if (!storeExecutor.isShutdown())
			storeExecutor.execute(() -> writeBitmap(bitmap));
	}

	@WorkerThread
	private void writeBitmap(Bitmap bitmap) {
		Date date = new Date();
		String name = new SimpleDateFormat("yyyyMMdd_HHmmss", Locale.US).format(date) + ".png";
		String title = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(date);
		ContentValues values = new ContentValues();
		File dir;
		if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.P) {
			dir = Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_PICTURES);
			if (!dir.exists() && !dir.mkdirs()) {
				runOnUiThread(() -> showToast(R.string.creating_picture_directory_failed));
				return;
			}
			File file;
			try {
				file = new File(dir, name);
				FileOutputStream stream = new FileOutputStream(file);
				bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream);
				stream.close();
			} catch (IOException e) {
				runOnUiThread(() -> showToast(R.string.creating_picture_file_failed));
				return;
			}
			values.put(MediaStore.Images.ImageColumns.DATA, file.toString());
		} else {
			values.put(MediaStore.Images.Media.DISPLAY_NAME, name);
			values.put(MediaStore.Images.Media.RELATIVE_PATH, "Pictures/");
			values.put(MediaStore.Images.Media.IS_PENDING, 1);
		}
		values.put(MediaStore.Images.ImageColumns.TITLE, title);
		values.put(MediaStore.Images.ImageColumns.MIME_TYPE, "image/png");
		ContentResolver resolver = getContentResolver();
		Uri uri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values);
		if (uri == null) {
			runOnUiThread(() -> showToast(R.string.storing_picture_failed));
			return;
		}
		if (Build.VERSION.SDK_INT > Build.VERSION_CODES.P) {
			try {
				ParcelFileDescriptor descriptor = getContentResolver().openFileDescriptor(uri, "w");
				if (descriptor == null) {
					runOnUiThread(() -> showToast(R.string.storing_picture_failed));
					return;
				}
				FileOutputStream stream = new FileOutputStream(descriptor.getFileDescriptor());
				bitmap.compress(Bitmap.CompressFormat.PNG, 100, stream);
				stream.close();
				descriptor.close();
			} catch (IOException e) {
				runOnUiThread(() -> showToast(R.string.storing_picture_failed));
				return;
			}
			values.clear();
			values.put(MediaStore.Images.Media.IS_PENDING, 0);
			resolver.update(uri, values, null, null);
		}
		Intent intent = new Intent(Intent.ACTION_SEND);
		intent.putExtra(Intent.EXTRA_STREAM, uri);
		intent.setType("image/png");
		runOnUiThread(() -> {
			ShareActionProvider share = (ShareActionProvider) MenuItemCompat.getActionProvider(menu.findItem(R.id.menu_item_share));
			if (share != null)
				share.setShareIntent(intent);
			showToast(name);
		});
	}

	private void showToast(String message) {
		Toast toast = Toast.makeText(getApplicationContext(), message, Toast.LENGTH_SHORT);
		toast.setGravity(Gravity.CENTER_HORIZONTAL | Gravity.CENTER_VERTICAL, 0, 0);
		toast.show();
	}

	private void showToast(int id) {
		showToast(getString(id));
	}

	@Override
	protected void onResume() {
		if (audioSource == AUDIO_SOURCE_USB) {
			UsbDevice attached = findSelectedUsbAudioDevice();
			if (attached != null)
				requestUsbHostPermission(attached, true);
			else if (usbHostVendorId >= 0)
				setStatus(R.string.usb_capture_disconnected);
		} else {
			startListening();
		}
		if (audioTrack != null)
			audioTrack.play();
		super.onResume();
	}

	private UsbDevice findSelectedUsbAudioDevice() {
		if (usbManager == null || usbHostVendorId < 0 || usbHostProductId < 0)
			return selectedUsbAudioDevice;
		for (UsbDevice device : usbManager.getDeviceList().values())
			if (device.getVendorId() == usbHostVendorId &&
					device.getProductId() == usbHostProductId)
				return device;
		return null;
	}

	@Override
	protected void onPause() {
		// Playback capture keeps decoding while other apps are in the foreground.
		if (audioSource == AUDIO_SOURCE_USB)
			stopUsbAudioCapture();
		else if (!playbackCapture)
			stopListening();
		if (audioTrack != null)
			audioTrack.pause();
		storeSettings();
		super.onPause();
	}

	@Override
	protected void onDestroy() {
		stopUsbAudioCapture();
		closeAudioFile();
		if (captureConnection != null)
			unbindService(captureConnection);
		captureConnection = null;
		if (audioManager != null)
			audioManager.unregisterAudioDeviceCallback(audioDeviceCallback);
		if (usbReceiverRegistered) {
			unregisterReceiver(usbReceiver);
			usbReceiverRegistered = false;
		}
		storeExecutor.shutdown();
		super.onDestroy();
	}
}
