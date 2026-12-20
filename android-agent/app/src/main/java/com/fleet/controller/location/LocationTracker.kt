package com.fleet.controller.location

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.Bundle
import android.os.Looper
import androidx.core.content.ContextCompat
import org.json.JSONObject

class LocationTracker(
    private val context: Context,
    private val onLocation: (JSONObject) -> Unit
) {
    private val locationManager = context.getSystemService(Context.LOCATION_SERVICE) as LocationManager
    private var tracking = false
    private var currentIntervalMs = 10_000L

    fun isTracking(): Boolean = tracking
    fun getIntervalMs(): Long = currentIntervalMs

    private val listener = object : LocationListener {
        override fun onLocationChanged(location: Location) {
            onLocation(toJson(location))
        }

        @Deprecated("Deprecated in API 29")
        override fun onStatusChanged(provider: String?, status: Int, extras: Bundle?) {}
        override fun onProviderEnabled(provider: String) {}
        override fun onProviderDisabled(provider: String) {}
    }

    fun hasLocationPermission(): Boolean {
        val fine = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(context, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun isLocationEnabled(): Boolean {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                locationManager.isLocationEnabled
            } else {
                locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }
        }.getOrDefault(false)
    }

    @SuppressLint("MissingPermission")
    fun start(intervalMs: Long = currentIntervalMs) {
        currentIntervalMs = intervalMs.coerceIn(1_000L, 3_600_000L)
        if (!hasLocationPermission() || tracking) return
        tracking = true
        val minDist = 0f
        val candidates = mutableListOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER, LocationManager.PASSIVE_PROVIDER)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            candidates.add(0, LocationManager.FUSED_PROVIDER)
        }
        candidates.forEach { provider ->
            runCatching {
                if (locationManager.isProviderEnabled(provider)) {
                    locationManager.requestLocationUpdates(
                        provider,
                        currentIntervalMs,
                        minDist,
                        listener,
                        Looper.getMainLooper()
                    )
                }
            }
        }
        getBestLastKnown()?.let { onLocation(toJson(it)) }
    }

    fun updateInterval(intervalMs: Long) {
        val safe = intervalMs.coerceIn(1_000L, 3_600_000L)
        currentIntervalMs = safe
        if (tracking) {
            stop()
            start(safe)
        }
    }

    fun stop() {
        if (!tracking) return
        tracking = false
        runCatching { locationManager.removeUpdates(listener) }
    }

    @SuppressLint("MissingPermission")
    fun getBestLastKnown(): Location? {
        if (!hasLocationPermission()) return null
        val providers = locationManager.getProviders(true)
        var best: Location? = null
        for (p in providers) {
            val loc = runCatching { locationManager.getLastKnownLocation(p) }.getOrNull() ?: continue
            if (best == null || loc.accuracy < best.accuracy || loc.time > best.time + 30_000) {
                best = loc
            }
        }
        return best
    }

    @SuppressLint("MissingPermission")
    fun requestSingleUpdate(): Boolean {
        if (!hasLocationPermission() || !isLocationEnabled()) return false
        getBestLastKnown()?.let { onLocation(toJson(it)) }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val provider = when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && locationManager.isProviderEnabled(LocationManager.FUSED_PROVIDER) -> LocationManager.FUSED_PROVIDER
                locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER) -> LocationManager.GPS_PROVIDER
                locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER) -> LocationManager.NETWORK_PROVIDER
                else -> null
            }
            if (provider != null) {
                runCatching {
                    locationManager.getCurrentLocation(
                        provider,
                        null,
                        ContextCompat.getMainExecutor(context)
                    ) { loc ->
                        if (loc != null) onLocation(toJson(loc))
                    }
                }
            }
        }
        if (tracking) {
            stop()
            start(currentIntervalMs)
        }
        return true
    }

    fun toJson(loc: Location): JSONObject = JSONObject().apply {
        put("lat", loc.latitude)
        put("lon", loc.longitude)
        put("accuracy", loc.accuracy.toDouble())
        put("speed", loc.speed.toDouble())
        put("bearing", loc.bearing.toDouble())
        put("altitude", loc.altitude)
        put("provider", loc.provider ?: "unknown")
        put("timestamp", loc.time / 1000L)
    }
}
