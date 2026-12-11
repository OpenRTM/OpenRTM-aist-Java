これは OpenRTM-aist-Java のリリースバージョン 2.1.0 です。
OpenRTM-aist-Java はデュアルライセンスのオープンソースのRTミドルウエアです。  

OpenRTM の設定、ビルド、インストールおよび RTコンポーネントの作成を行う前に、  
以下の文書をよくお読みください。

files:  
README      - このファイルの英語版  
README.jp   - このファイル  
COPYRIGHT   - 著作権表示およびライセンスについて  
COPYING.LIB - LGPL (GNU劣等一般公衆利用許諾契約書)  
INSTALL     - インストール手順(英語版)  
INSTALL.jp  - インストール手順  

このプロジェクトは、[コントリビュータ行動規範](.github/CODE_OF_CONDUCT.md)を遵守します。  
受け入れられない振る舞いがあれば n-ando@aist.go.jp まで報告してください。  

# ドキュメントとIssueトラック  
- [Official Site](http://openrtm.org)
- [Issue Tracking](https://github.com/OpenRTM/OpenRTM-aist-Java/issues)

# ORB の選択

OpenRTM-aist-Java は、既定では JDK 8 と `idlj`、JDK の ORB でビルドします。
ORB として [rustorb](https://github.com/rustorb/rustorb) を選ぶこともできます
（選択肢の一つで、既定のビルドは変わりません）。

```sh
pip install "rustorb-idl>=0.9.0"  # idlj の代わりに使う IDL コンパイラ
cd jp.go.aist.rtm.RTC
ant buildAllRustOrb -Drustorb.jar=/path/to/rustorb-0.9.0.jar
```

rustorb 0.9.0 以降（[リリース](https://github.com/rustorb/rustorb/releases)の jar と
ネイティブライブラリ `librustorb_ffi`）と JDK 22 以降が必要です（rustorb の Java
ランタイムは FFM API を使います）。
ORB に依存するクラスは `src/jp/go/aist/ForRustOrb` のものを使います。ソースは
`build-rustorb/` に写してからビルドするので、ソースツリーは変わりません。
実行時は rustorb の jar をクラスパスに入れ、`librustorb_ffi` の場所を指定します。

```sh
java --enable-native-access=ALL-UNNAMED \
     -Drustorb.ffi.library=/path/to/librustorb_ffi.so \
     -cp jar/OpenRTM-aist-2.1.0.jar:/path/to/rustorb-0.9.0.jar:... MyComp
```

# 貢献方法  
[the contlibute guideline](https://github.com/OpenRTM/OpenRTM-aist-Java/wiki/How-to-Contribute)をお読みください.

- [バグ報告](https://github.com/OpenRTM/OpenRTM-aist-Java/wiki/How-to-Contribute#バグ報告)
- [機能追加の提案](https://github.com/OpenRTM/OpenRTM-aist-Java/wiki/How-to-Contribute#機能追加の提案)
- [問い合わせ](https://github.com/OpenRTM/OpenRTM-aist-Java/wiki/How-to-Contribute#問い合わせ)
- [Pull Request](https://github.com/OpenRTM/OpenRTM-aist-Java/wiki/How-to-Contribute#pull-request)
