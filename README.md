This is a release of OpenRTM-aist-Java-2.1.0, dual-license open source RT-Middleware.

Carefully read the following files before you configure, build, install  
OpenRTM and develop RT-Components.

files:  
README      - This file  
README.jp   - Japanese Version of This file  
COPYRIGHT   - Copyright Notice and License Information  
COPYING.LIB - LGPL Terms and Conditions  
INSTALL     - Installation Instructions  
INSTALL.jp  - Installation Instructions (Japanese)  

This project adheres to the Contributor Covenant [code of conduct](.github/CODE_OF_CONDUCT.md).   
Please report unacceptable behavior to n-ando@aist.go.jp .

# Resources
- [Official Site](http://openrtm.org)
- [Issue Tracking](https://github.com/OpenRTM/OpenRTM-aist-Java/issues)

# Choosing the ORB

By default OpenRTM-aist-Java is built with JDK 8, `idlj` and the ORB of the
JDK. [rustorb](https://github.com/rustorb/rustorb) can be chosen as the ORB
instead (one more option; the default build is unchanged):

```sh
pip install "rustorb-idl>=0.9.0"  # IDL compiler, used in place of idlj
cd jp.go.aist.rtm.RTC
ant buildAllRustOrb -Drustorb.jar=/path/to/rustorb-0.9.0.jar
```

This needs rustorb 0.9.0 or later (the jar and the native library
`librustorb_ffi` of a [release](https://github.com/rustorb/rustorb/releases))
and JDK 22 or later (rustorb's Java runtime uses the FFM API).
The ORB-dependent classes come from `src/jp/go/aist/ForRustOrb`; the
sources are copied to `build-rustorb/` and the source tree is not changed.
At run time, put rustorb's jar on the class path and tell it where
`librustorb_ffi` is:

```sh
java --enable-native-access=ALL-UNNAMED \
     -Drustorb.ffi.library=/path/to/librustorb_ffi.so \
     -cp jar/OpenRTM-aist-2.1.0.jar:/path/to/rustorb-0.9.0.jar:... MyComp
```

# How To Contribute
Please read [the contlibute guideline](https://github.com/OpenRTM/OpenRTM-aist-Java/wiki/How-to-Contribute).

- [Bug Report](https://github.com/OpenRTM/OpenRTM-aist-Java/wiki/How-to-Contribute#バグ報告)
- [Feature Request](https://github.com/OpenRTM/OpenRTM-aist-Java/wiki/How-to-Contribute#機能追加の提案)
- [Inquiry](https://github.com/OpenRTM/OpenRTM-aist-Java/wiki/How-to-Contribute#問い合わせ)
- [Pull Request](https://github.com/OpenRTM/OpenRTM-aist-Java/wiki/How-to-Contribute#pull-request)
