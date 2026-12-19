package com.benton.izukijs.ui.common

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import com.benton.izukijs.R
import com.benton.izukijs.controller.usb.UsbOtgStatus

@Composable
internal fun UsbOtgConnectionStatus(status: UsbOtgStatus) {
    val label = when (status) {
        UsbOtgStatus.UNSUPPORTED -> R.string.ctrl_usb_otg_unsupported
        UsbOtgStatus.DISCONNECTED -> R.string.ctrl_usb_otg_disconnected
        UsbOtgStatus.MULTIPLE -> R.string.ctrl_usb_otg_multiple
        UsbOtgStatus.PERMISSION_REQUIRED -> R.string.ctrl_usb_otg_permission_required
        UsbOtgStatus.PERMISSION_PENDING -> R.string.ctrl_usb_otg_permission_pending
        UsbOtgStatus.CONNECTING -> R.string.ctrl_usb_otg_connecting
        UsbOtgStatus.READY -> R.string.ctrl_usb_otg_ready
        UsbOtgStatus.ERROR -> R.string.ctrl_usb_otg_error
    }
    Text(
        stringResource(label),
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        style = MaterialTheme.typography.bodySmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
    )
}
