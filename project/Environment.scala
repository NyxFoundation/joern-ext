object Environment {

  object OperatingSystemType extends Enumeration {
    type OperatingSystemType = Value
    val Windows, Linux, Mac, Unknown = Value
  }

  object ArchitectureType extends Enumeration {
    type ArchitectureType = Value
    val X86, ARMv8 = Value
  }

  lazy val operatingSystem: OperatingSystemType.OperatingSystemType =
    if (scala.util.Properties.isMac) OperatingSystemType.Mac
    else if (scala.util.Properties.isLinux) OperatingSystemType.Linux
    else if (scala.util.Properties.isWin) OperatingSystemType.Windows
    else OperatingSystemType.Unknown

  lazy val architecture: ArchitectureType.ArchitectureType =
    if (scala.util.Properties.propOrNone("os.arch").contains("aarch64")) ArchitectureType.ARMv8
    else ArchitectureType.X86
}
