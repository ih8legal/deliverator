# Preserve line numbers for retracing while allowing R8 to emit its mapping ID
# as the source file name.
-keepattributes LineNumberTable

# Navigation resolves the Service enum argument of AddParcelPage by name when building the NavHost
# graph, so keep the enum class name and its constants intact in release builds.
-keepnames class dev.itsvic.parceltracker.api.Service
-keepclassmembers enum dev.itsvic.parceltracker.api.Service { *; }
