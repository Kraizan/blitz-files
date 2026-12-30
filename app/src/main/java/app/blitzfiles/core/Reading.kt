package app.blitzfiles.core

import android.os.ParcelFileDescriptor
import app.blitzfiles.NativeCore

/** The file at [path], to read, or null. Any bytes make a name here. Blocking. */
fun openForReading(path: ByteArray): ParcelFileDescriptor? =
    NativeCore.openRead(path).takeIf { it >= 0 }?.let(ParcelFileDescriptor::adoptFd)
