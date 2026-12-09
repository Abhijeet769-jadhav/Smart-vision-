package com.smartvision.app.core.permissions

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.ContextCompat

data class PermissionStatus(
    val bluetoothGranted: Boolean,
    val locationGranted: Boolean,
    val microphoneGranted: Boolean,
    val cameraGranted: Boolean,
    val notificationsGranted: Boolean
) {
    val allCoreGranted: Boolean
        get() = bluetoothGranted && locationGranted && microphoneGranted && cameraGranted
}

object PermissionHelper {

    fun requiredBluetoothPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            listOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        } else {
            listOf(
                Manifest.permission.BLUETOOTH,
                Manifest.permission.BLUETOOTH_ADMIN,
                Manifest.permission.ACCESS_FINE_LOCATION
            )
        }

    fun requiredLocationPermissions(): List<String> = listOf(
        Manifest.permission.ACCESS_FINE_LOCATION,
        Manifest.permission.ACCESS_COARSE_LOCATION
    )

    fun requiredNotificationPermissions(): List<String> =
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            listOf(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            emptyList()
        }

    fun allOnboardingPermissions(): Array<String> {
        val list = mutableSetOf<String>()
        list.addAll(requiredBluetoothPermissions())
        list.addAll(requiredLocationPermissions())
        list.add(Manifest.permission.RECORD_AUDIO)
        list.add(Manifest.permission.CAMERA)
        list.addAll(requiredNotificationPermissions())
        return list.toTypedArray()
    }

    fun hasPermissions(context: Context, permissions: Collection<String>): Boolean =
        permissions.all {
            ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
        }

    fun checkStatus(context: Context): PermissionStatus = PermissionStatus(
        bluetoothGranted = hasPermissions(context, requiredBluetoothPermissions()),
        locationGranted = hasPermissions(context, listOf(Manifest.permission.ACCESS_FINE_LOCATION)),
        microphoneGranted = hasPermissions(context, listOf(Manifest.permission.RECORD_AUDIO)),
        cameraGranted = hasPermissions(context, listOf(Manifest.permission.CAMERA)),
        notificationsGranted = hasPermissions(context, requiredNotificationPermissions())
    )
}
