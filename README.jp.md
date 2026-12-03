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

## JacORB と JBoss OpenJDK ORB のビルド

IDL の Java コード生成には JDK 8 の idlj を使用します。JAVA_HOME に JDK 8 を指定し、
リポジトリのルートから次の形式でライブラリをビルドします。

```text
python scripts/test-coverage.py --orb jacorb --orb-jar jacorb-3.9.jar --orb-jar jacorb-omgapi-3.9.jar --orb-jar slf4j-api-1.7.14.jar --build-jar build/openrtm-jacorb.jar
python scripts/test-coverage.py --orb jboss --orb-java-home "path/to/jdk-17" --orb-jar openjdk-orb-10.1.3.Final.jar --orb-jar jakarta.transaction-api-2.0.1.jar --build-jar build/openrtm-jboss.jar
```

起動時には、作成した OpenRTM の JAR、指定した ORB とその依存 JAR、
および jp.go.aist.rtm.RTC/lib の JAR を Java のクラスパスに追加します。
rtcd のメインクラスは rtcd.rtcd です。Windows のクラスパス区切りは ;、Linux では : です。

| ORB | 使用する Java | JVM のシステムプロパティ |
| --- | --- | --- |
| JacORB 3.9 | JDK 8 | org.omg.CORBA.ORBClass=org.jacorb.orb.ORB、org.omg.CORBA.ORBSingletonClass=org.jacorb.orb.ORBSingleton |
| JBoss OpenJDK ORB 10.1.3.Final | JDK 17 以降 | org.omg.CORBA.ORBClass=com.sun.corba.se.impl.orb.ORBImpl、org.omg.CORBA.ORBSingletonClass=com.sun.corba.se.impl.orb.ORBSingleton |

システムプロパティは java に -D名前=値 で渡します。JacORB の通常の CDR データポートは
ビッグエンディアンで接続します。CORBA over TLS を使用する場合は JacORB を選択します。

選択した ORB で回帰テストを実行するには、ビルドコマンドの --build-jar と出力ファイルの代わりに
--tools-dir <テスト用 JAR のディレクトリ> --output <レポート出力先> を指定します。
--test-pattern OrbInteroperabilityTest を追加すると、独立した ORB インスタンス間の
IIOP 経由の CDR 転送を確認できます。
\n\n## Fluent Forward へのログ転送

Fluentd または Fluent Bit の Forward 入力を起動し、`rtc.conf` に出力先を設定します。

```ini
logger.logstream.fluentd.output0.tag: openrtm
logger.logstream.fluentd.output0.host: 127.0.0.1
logger.logstream.fluentd.output0.port: 24224
```

この出力は認証なしの TCP を使用します。転送はバックグラウンドで行われ、キューが満杯の場合や送信に失敗した場合は該当のログを破棄します。

## 静的 FSM の CORBA 公開

静的 FSM を持つ RTC は、`onInitialize()` で状態マシンを作成した後に
`publishFsmService(machine, structure)` を呼び出せます。
クライアントは `get_sdo_service(ExtendedFsmServiceHelper.id())` でサービスを取得し、
現在の状態と構造メタデータを参照できます。
`set_fsm_structure()` は構造メタデータを更新します。状態遷移は Java の状態クラスが定義します。

## Linux のリアルタイム実行コンテキスト

`rtc.conf` で `RTPreemptEC` を選択すると、実行コンテキストのワーカースレッドに Linux のリアルタイムスケジューリングを適用します。

```ini
exec_cxt.periodic.type: RTPreemptEC
exec_cxt.periodic.rate: 1000
exec_cxt.periodic.policy: fifo
exec_cxt.periodic.priority: 1
exec_cxt.periodic.wait_offset: 0
exec_cxt.periodic.lock_memory: NO
```

`policy` は `fifo` または `rr`、`priority` は 1〜99、`wait_offset` の単位はナノ秒です。
起動には、指定した優先度を設定できる権限が必要です。
`lock_memory: YES` は JVM プロセス全体の現在および将来のメモリをロックするため、既定値は `NO` です。

## JacORB での CORBA over TLS

JacORB 向けのソース（`src/jp/go/aist/ForJacOrb`）を使ったビルドでは、`rtc.conf` で CORBA over TLS を有効にできます。接続する両端に、秘密鍵と相手側の信頼アンカーを含むキーストアを用意します。

```ini
corba.ssl.enable: YES
corba.ssl.keystore: /path/to/identity.jks
corba.ssl.keystore_type: JKS
corba.ssl.port: 2811
```

起動前にキーストアのパスワードを環境変数 `OPENRTM_SSL_KEYSTORE_PASSWORD` に設定します。
`corba.ssl.port: 0` は TLS ポートを自動選択します。クライアントはサーバーが発行した IOR を使用します。
TLS 有効時は両端の証明書が必要です。標準の Sun ORB ビルドで TLS を要求すると起動エラーになります。

## CSP チャネル

`CSPInPort` と `CSPOutPort` を作成し、RTC の `addPort()` で登録します。コンストラクターにはポート名とペイロードの型名を渡します。接続時は `dataport.interface_type=csp_channel`、`dataport.dataflow_type=duplex`、`dataport.marshaling_type=cdr` を指定できます。省略時は同じ値が設定されます。

受信側は `readCdr(timeoutMillis)`、送信側は `writeCdr(frame, timeoutMillis)` を呼び出します。フレームはシリアライズ済みの CDR バイト列です。型とバイト順は両端で揃えてください。各ポートは1接続を持ち、同時に実行できる読み取りまたは書き込みは1件です。待機時間はミリ秒で指定します。リモート呼び出し自体のタイムアウトは ORB の設定に従います。

複数の入力のうち先に受信できた1件を処理するには、入力ポートを `CSPManager` に渡します。

```java
CSPManager selector = new CSPManager(Arrays.asList(leftInput, rightInput));
CSPManager.SelectedInput selected = selector.selectRead(1000);
if (selected != null) {
    handleFrame(selected.getPort(), selected.getFrame());
}
```

選択中は、同じ入力ポートで個別の読み取りや別の選択を開始できません。タイムアウト、または候補がすべて切断された場合には `null` が返ります。

送信と受信の候補を同時に待つ場合は、`CSPManager.select()` に入力一覧と、出力ポートごとの送信フレームを渡します。

```java
CSPManager.SelectedOperation selected = CSPManager.select(
    Collections.singletonList(input),
    Collections.singletonMap(output, encodedFrame),
    1000);
if (selected != null && selected.getInputPort() != null) {
    handleFrame(selected.getInputPort(), selected.getFrame());
} else if (selected != null) {
    handleSent(selected.getOutputPort());
}
```

入力または出力の候補を空にすると、片方向だけを選択できます。選択中に同じポートで別の読み書きは開始できません。転送の応答が失われて結果を確認できない場合、その選択は他の候補に進まず `null` を返します。

## SNMP Manager 用の Java RTC 計測

計測対象の Java マネージャーの `rtc.conf` に次の設定を入れます。

```ini
snmp.measure.enabled: YES
snmp.measure.runtime_dir: /run/rtm/measure
snmp.measure.interval: 1
snmp.measure.warmup: 3
snmp.measure.write_interval: 5
```

計測ファイルは `runtime_dir/<manager.instance_name>.json` に出力されます。マスターマネージャー自身も計測する場合は `snmp.measure.master: YES` を設定します。
プロセス全体の CPU、RTC の `on_execute` に費やしたスレッド CPU、および標準 CDR データポートの送受信メッセージ数とバイト数を記録します。CPU の単位は1コアを100%とした使用率です。
メモリの単位は MiB です。Linux ではプロセスの USS（private clean と private dirty の合計）、Windows ではプロセスの Private Bytes を計測します。既存の収集形式に合わせ、どちらも `process.uss_mb` に書き出します。
RTC ごとの `memory_mb` は、空のマネージャーからのプロセスメモリ増分を、登録中の RTC に配分した推定値です。各 RTC の生成前後で計測した増分を配分の重みとし、増分が不明か合計がゼロの場合は均等に配分します。対応するプラットフォームのメモリ値を取得できない場合、関連する値は `null` になります。

## Java SNMP Manager のホスト監視

`jp.go.aist.rtm.RTC.snmp.SNMPManager` は、明示的に設定した監視先に SNMPv2c の GET を送信します。設定ファイルの例です。

```ini
snmp.targets: 192.0.2.10, 192.0.2.11
snmp.port: 161
snmp.community: monitoring
snmp.get_interval: 3
snmp.timeout: 1
```

OpenRTM-aist-Java の JAR と依存 JAR をクラスパスに含めて、次のように起動します。

```text
java -cp <classpath> jp.go.aist.rtm.RTC.snmp.SNMPManager -f rtc.conf
```

`--once` を付けると1巡で終了します。標準出力は TSV で、監視先、エージェント名、稼働時間、CPU・メモリ使用率、応答時間を表示します。応答のない監視先もエラー列に記録し、ほかの監視を続けます。CPU は連続する2回のカウンター値から算出するため、初回の値は空欄です。CPU とメモリは UCD-SNMP-MIB の値を使用します。

### トラップによる監視先の追加

次の設定で SNMPv2c トラップを受信します。`snmp.targets` に固定の監視先を併記できます。

```ini
snmp.discovery_mode: trap
snmp.trap_address: 192.0.2.20
snmp.trap_port: 162
snmp.discovery.max_targets: 256
manager.instance_name: java-monitor
```

C++ 版と同じ `Register Device` または `Register Device Reply` を受信すると、パケットの送信元 IP を定期監視に追加します。`Register Device` には、送信元の同じトラップポートへ `Register Device Reply` を返します。有効なトラップは標準エラー出力へ、定期監視結果は従来どおり標準出力へ出します。`--once` はトラップの到着を待たず、その時点の監視先を1巡します。

### sysName による能動探索

`snmp.discovery_mode: sysname` を指定すると、明示された IPv4 範囲に対して `sysName.0` を取得します。空でない名前が返ったアドレスを定期監視に追加します。

```ini
snmp.discovery_mode: sysname
snmp.ip_ranges: 192.0.2.10, 192.0.2.20-192.0.2.29, 198.51.100.0/28
snmp.discovery_interval: 60
snmp.discovery.max_candidates: 4096
snmp.discovery.max_targets: 256
```

単一 IPv4 アドレス、両端を含む範囲、CIDR をカンマで区切って指定できます。`snmp.ip_mask` と `snmp.ip_range_min`／`snmp.ip_range_max` の組み合わせも使えます。CIDR は通常のネットワークアドレスとブロードキャストアドレスを除き、`/31` と `/32` は全アドレスを含みます。`snmp.own_ip` は探索対象から除外します。

探索は初回に行い、`snmp.discovery_interval` が正の値なら指定された秒数ごとに未発見のアドレスを再確認します。`0` は初回のみです。固定監視先の `snmp.targets` も併用できます。

### SQLite への保存

SNMP Manager の設定に次を追加すると、監視結果と受信トラップを SQLite に保存します。

```ini
snmp.db.enabled: YES
snmp.db.path: snmpmgr.db
snmp.db.retention_hours: 24
```

保存を有効にする場合は SQLite JDBC ドライバーと、そのバージョンが必要とする実行時依存 JAR を SNMP Manager のクラスパスに追加します。SQLite 組み込みの Xerial ドライバーでは `sqlite-jdbc` JAR を使います。

ホストの監視結果は `metrics`、受信トラップは `events`、稼働時間は `custom_metrics` の `sys_uptime_centiseconds` に保存します。保存期間の単位は時間です。`0` を指定すると期限による削除を無効にできます。

### RTC 計測ファイルの収集

SQLite 保存を有効にした SNMP Manager に、計測ファイルの出力先を指定します。

```ini
snmp.measure.enabled: YES
snmp.measure.runtime_dir: /run/rtm/measure
snmp.measure.save_interval: 10
```

Java または C++／Python の計測モジュールが出力したローカルの JSON を読み、RTC ごとの CPU、メモリ、ポート統計を `rtc_measurements` に保存します。タイムスタンプは計測ファイルの `updated` を使います。ロボット名がファイルにない場合は収集側の `manager.instance_name` を使います。

収集間隔の単位は秒です。監視ループの各巡回で収集時期を確認します。同一内容のファイルは、ファイル名を変更したりプロセスを再起動したりしても重複保存されません。取り込みには SQLite の JSON 関数が必要です。

### 計測値からの配置プロファイル生成

RTC 計測ファイルの収集を有効にすると、次の設定で集計と `placement.xml` の出力を調整できます。

```ini
snmp.measure.dir: measured
snmp.measure.min_samples: 10
snmp.measure.max_runs: 20
snmp.measure.cpu_stat: max
snmp.placement.environment: lab
```

同一 RTC の同一実行については最新のスナップショットを使います。言語と RTC 型ごとに、最低サンプル数を満たす直近の実行を集計します。CPU とメモリの平均値はサンプル数で重み付けします。`snmp.measure.cpu_stat` は配置用の CPU 値として `avg`、`max`、`p95` のいずれかを選びます。

出力先は `<snmp.measure.dir>/<manager.instance_name>/<言語>/<RTC 型>/placement.xml` です。パス要素に使えない文字は置換します。収集時点で参照できる JSON から実行識別情報を取り込みます。 メモリの最大値を取得できなかったプロファイルは `incomplete` として出力します。

### RTC の配置計画

`RtcPlacementPlanner` は `placement.xml` の CPU・メモリ見積もりを使い、指定順の配置先に first-fit で RTC を割り当てます。

```ini
snmp.placement.profile_dir: placement, measured
snmp.placement.environment: lab
snmp.placement.targets: robot1, robot2
snmp.placement.targets.robot1.cpu_free: 150
snmp.placement.targets.robot1.mem_free_mb: 512
snmp.placement.targets.robot1.modules: Java/Camera
snmp.placement.targets.robot1.tags: camera
snmp.placement.targets.robot2.cpu_free: 100
snmp.placement.targets.robot2.mem_free_mb: 256
snmp.placement.targets.robot2.running_languages: Java
snmp.placement.rtcs: Camera0
snmp.placement.rtcs.Camera0.type: Camera
snmp.placement.rtcs.Camera0.language: Java
```

`cpu_free` の単位は1コアを100とする使用率、`mem_free_mb` の単位は MiB です。`modules` を指定すると利用可能な型を絞れます。プロファイルに必要タグがある場合、そのタグを持つ配置先だけが候補になります。既に稼働している言語を `running_languages` に示すと、その言語のマネージャーの追加メモリを計上しません。固定する RTC には `snmp.placement.rtcs.<名前>.target` を指定します。

```text
java -cp <classpath> jp.go.aist.rtm.RTC.snmp.RtcPlacementPlanner -f rtc.conf
```

全 RTC を割り当てられ、生成引数と接続設定の検証に通った場合に、配置計画を TSV で出力します。プレビューでは CORBA マネージャーへの接続やポートの照会を行いません。RTC の生成には `--apply` が必要です。

### SNMP で空き容量を取得

配置先ごとに `snmp_host` と `cpu_cores` を指定すると、プランナーは SNMPv2c で計画時の CPU とメモリの空き容量を取得します。次の例では、4 論理コアのホストの CPU 使用率が 25% なら、空き容量を 300 として扱います。

```ini
snmp.placement.targets.robot1.snmp_host: 192.0.2.10
snmp.placement.targets.robot1.cpu_cores: 4
snmp.placement.sample_interval_ms: 1000
```

CPU 使用率は UCD-SNMP-MIB のカウンターを2回取得して算出し、空きメモリは同 MIB の `memAvailReal` を MiB に換算します。接続には `snmp.port`、`snmp.community`、`snmp.timeout` が適用されます。同じホスト名は一度だけ指定できます。`snmp_host` を設定した配置先では計測値が `cpu_free` と `mem_free_mb` に優先されます。必須の測定値が得られない場合は計画を中止します。固定値を使う配置先と混在できます。

### 配置計画の適用

実際に RTC を生成するには、配置先の既存スレーブマネージャーの CORBA オブジェクト参照を設定します。

```ini
snmp.placement.targets.robot1.manager_ref: corbaloc:iiop:192.0.2.10:2810/manager
```

`manager_ref` には IOR も使えます。生成に使う実装 ID は `placement.xml` の `rtcId` です。個別に指定する場合は `snmp.placement.rtcs.<名前>.module` に実装 ID または完全な RTC ID を設定します。

```text
java -cp <classpath> jp.go.aist.rtm.RTC.snmp.RtcPlacementPlanner -f rtc.conf --apply
```

適用前に、使用する全配置先のマネージャー参照と既存 RTC の名前を確認します。生成途中で失敗した場合はそこで停止し、確認済みの RTC 名を表示します。その RTC は配置先に残ります。配置先の空き容量は計画時点の値です。

生成時に RTC の既定のコンフィギュレーションセットへ値を渡すには、`snmp.placement.rtcs.<名前>.parameters.<パラメーター名>` を指定します。

```ini
snmp.placement.rtcs.Camera0.parameters.frame_rate: 30
```

パラメーター名には英数字、アンダースコア、ハイフンを使えます。値に `?`、`&`、`=`、制御文字が含まれる場合は、マネージャーの生成引数として渡せないため、適用を開始する前にエラーになります。配置先のマネージャーで型別またはインスタンス別の設定が同じキーに指定されている場合は、マネージャーの設定が優先されます。

### 配置した RTC のデータポートを接続

`--apply` で、同じ計画で生成した RTC のデータ出力ポートとデータ入力ポートを接続できます。コネクタ名を `connections` に列挙し、接続元と接続先を `インスタンス名/ポート名` で指定します。

```ini
snmp.placement.connections: camera_to_viewer
snmp.placement.connections.camera_to_viewer.from: Camera0/image
snmp.placement.connections.camera_to_viewer.to: Viewer0/image
```

インターフェースの既定値は `corba_cdr` です。両ポートが対応するインターフェースを `connections.<コネクタ名>.interface_type` で指定できます。`direct` を指定する場合は、両 RTC を同じマネージャーに配置します。転送方式の既定値は `push` です。`connections.<コネクタ名>.dataflow_type` に `pull` を指定すると、入力ポートがデータを取得する方式に切り替えられます。

`push` の場合は、次のように購読方式と送信頻度を指定できます。`subscription_type` は `flush`、`new`、`periodic` のいずれかを指定でき、省略するとポートの既定値が使われます。`periodic` を指定する場合は、`publisher.push_rate` に正の送信頻度を Hz 単位で指定します。

```ini
snmp.placement.connections.camera_to_viewer.subscription_type: periodic
snmp.placement.connections.camera_to_viewer.publisher.push_rate: 25
```

`new` と `periodic` では、`publisher.push_policy` に `all`、`fifo`、`skip`、`new` を指定できます。`skip` を使う場合は `publisher.skip_count` に 0 以上の整数を指定します。バッファーの要素数は `buffer.length` に正の整数で指定し、必要に応じて `inport.buffer.length` と `outport.buffer.length` でポートごとに上書きできます。

すべての RTC を生成してからポート名と方向を確認し、指定順で接続します。`--activate` を併用した場合は、すべての接続が成功してからアクティブ化します。途中で失敗した場合は後続の接続を中止し、生成済みの RTC と確認済みの接続を表示します。

### 配置した RTC のアクティブ化

```text
java -cp <classpath> jp.go.aist.rtm.RTC.snmp.RtcPlacementPlanner -f rtc.conf --apply --activate
```

`--activate` を指定すると、RTC の生成と設定されたポート接続が完了した後、各 RTC が所有する先頭の実行コンテキストを確認してから、計画の順序でアクティブ化を要求します。要求の直後に RTC の状態を読み取り、`ERROR_STATE` を検出した場合は処理を中止します。非同期実行コンテキストでは、要求の受理後に状態が遷移することがあります。途中で失敗した場合は後続の要求を停止し、生成済みの RTC と、それまでにアクティブ化要求に成功した RTC を表示します。生成済みの RTC は配置先に残ります。

### 稼働中の RTC を別のマネージャーへ移す

`--move-from <移行元マネージャー>/<移行元 RTC>` を指定すると、配置計画の RTC を移行先として使えます。移行先の RTC は、元と同じ型で別のインスタンス名にします。移行先を `snmp.placement.targets` に列挙し、移行元と移行先それぞれの `snmp.placement.targets.<名前>.manager_ref` を指定します。

複数台を移行する場合は、`--move-from robot1/Camera0,robot1/Viewer0` のようにカンマで列挙します。移行元は `snmp.placement.rtcs` に列挙した移行先 RTC と順番に対応します。適用は順次行われ、途中で失敗した場合は実行中の移行を復旧し、すでに完了した移行を表示します。

```text
java -cp <classpath> jp.go.aist.rtm.RTC.snmp.RtcPlacementPlanner -f rtc.conf --move-from robot1/Camera0
java -cp <classpath> jp.go.aist.rtm.RTC.snmp.RtcPlacementPlanner -f rtc.conf --move-from robot1/Camera0 --apply
```

1 行目はプレビューです。適用時は、移行先で RTC を生成し、元で選択されているコンフィギュレーションセットをコピーしてから切り替えます。元を非アクティブ化し、既存の相手ポートを移行先につなぎ替え、移行先をアクティブ化します。接続名と設定を引き継ぎ、切り替え先のコネクタには新しい ID を割り当てます。対応するのは、所有実行コンテキストが一つで外部実行コンテキストに参加していない RTC と、相手が別 RTC の2ポート間 `corba_cdr` 接続（`push` または `pull`）です。移行中は両 RTC の設定・接続・状態を別クライアントから変更しないでください。

切り替えに失敗すると、元の接続とアクティブ状態の復旧を試みます。通信断などで復旧を確認できない場合は、その旨を表示します。移行元は成功後も非アクティブの状態で残り、失敗時に生成済みの移行先 RTC も確認用に残ります。RTC 内部の実行状態、バッファー内のデータ、および選択されていない設定セットは移行対象外です。設定セットのコピーは移行先の初期化後・アクティブ化前に行います。

### 負荷しきい値による自動再配置

`--watch` と `--move-from` を併用すると、移行元ホストの CPU・メモリ使用率を SNMP で監視します。監視対象のしきい値のうち少なくとも一つに到達した測定が指定回数連続すると、配置先の空き容量を測り直し、移行計画を作ります。CPU 使用率はホスト全体を 100% とする値です。

```ini
snmp.placement.targets.robot1.snmp_host: 192.0.2.10
snmp.placement.targets.robot2.snmp_host: 192.0.2.11
snmp.placement.targets.robot2.cpu_cores: 4
snmp.placement.watch.cpu_pct: 85
snmp.placement.watch.memory_pct: 90
snmp.placement.watch.samples: 3
snmp.placement.watch.interval_ms: 3000
snmp.placement.watch.timeout_ms: 300000
```

しきい値は CPU とメモリの少なくとも一方を指定します。指定した指標の計測が欠落した場合は連続回数をリセットします。配置先の候補は `snmp_host` と `cpu_cores` を設定した別ホストです。応答しない候補を除き、十分な空き容量がなければ監視を続けます。

```text
java -cp <classpath> jp.go.aist.rtm.RTC.snmp.RtcPlacementPlanner -f rtc.conf --move-from robot1/Camera0 --watch
java -cp <classpath> jp.go.aist.rtm.RTC.snmp.RtcPlacementPlanner -f rtc.conf --move-from robot1/Camera0 --watch --apply
```

1 行目は計画を表示して終了します。2 行目は条件を満たした時点で移行を 1 回実行して終了します。同じマネージャーにある複数 RTC も、`--move-from` に列挙して一括で監視・移行できます。監視時間内に移行先を確保できなければエラーで終了します。タイムアウトは移行を始めるまでの監視に適用されます。進行中の SNMP 問い合わせはその応答待ち時間までかかる場合があります。

`--watch --apply --follow` を指定すると、全 RTC を収容できる一つのマネージャーへ移行し、移行先を新しい監視対象として監視を続けます。全候補を `snmp.placement.targets` に列挙し、各候補の `snmp_host`、`cpu_cores`、`manager_ref` を設定します。`snmp.placement.follow.cooldown_ms` の既定値は 60000 です。`snmp.placement.follow.max_batches` で最大移行回数を指定できます。既定値の 0 では回数に上限がありません。2 回目以降の移行では衝突防止用の接尾辞をインスタンス名に付けます。移行済みの旧 RTC は非アクティブで残るため、継続運用では不要になった旧インスタンスを回収してください。移行に失敗すると監視を停止します。

### ROS 1・ROS 2・DDS とのトピック連携

既存のデータポートからトピックに直接接続するには、マネージャー起動時に JVM オプション `-Dopenrtm.topic.helper=/path/to/topic_bridge.py` を設定します。Python 実行ファイルは `-Dopenrtm.topic.python=python3` で指定できます。コネクタは対象のポート一つで構成し、`dataport.interface_type` に `ros1`、`ros2`、`dds` のいずれかを指定します。Java コードからは `TopicPortTransport.connect` でポートの型を自動設定でき、配置プランナーでも次のように指定できます。

```ini
snmp.placement.connections: ros_input
snmp.placement.connections.ros_input.interface_type: ros2
snmp.placement.connections.ros_input.to: Controller0/command
snmp.placement.connections.ros_input.topic.name: /command
snmp.placement.connections.ros_input.topic.depth: 10
snmp.placement.connections.ros_input.topic.reliability: best_effort
snmp.placement.connections.ros_input.topic.durability: volatile
snmp.placement.connections.ros_input.topic.domain: 0
```

受信には `to`、送信には `from` だけを指定します。対応する RTC 型は `TimedLong`、`TimedDouble`、`TimedBoolean` で、ROS 側はそれぞれ `Int32`、`Float64`、`Bool`、DDS 側は対応する `RTC::Timed*` 型です。ROS 2 と DDS は `reliable` / `best_effort`、`volatile` / `transient_local` に対応します。ROS 1 は TCPROS を使い、送信側の `transient_local` をラッチ配信に対応付けます。Python 実行ファイルとヘルパーは各マネージャーの JVM 設定から選ばれます。

#### 組み込み RTC として使う場合

`TimedLongTopicBridge` は、RTC の `TimedLong` ポートと外部トピックをつなぐ RTC です。Java 側は JDK 8 で動作し、RTC のアクティブ化時に、指定した Python 環境で `jp.go.aist.rtm.RTC/tools/topic_bridge.py` を起動します。

| `backend` | Python 環境に必要なもの | トピック型 |
| --- | --- | --- |
| `ros1` | `rospy` と `std_msgs` | `std_msgs/Int32` |
| `ros2` | `rclpy` と `std_msgs` | `std_msgs/msg/Int32` |
| `dds` | `cyclonedds` | `RTC::TimedLong` |

`direction: publish` は RTC の `in` ポートから外部へ送信し、`direction: subscribe` は外部から受信して RTC の `out` ポートへ出力します。RTC 側は `corba_cdr` の `push` で接続します。DDS は値とタイムスタンプを転送します。ROS の `Int32` はタイムスタンプを持たないため、受信時にブリッジが時刻を付けます。

```ini
manager.components.precreate: TimedLongTopicBridge?instance_name=TopicBridge0
transport.TopicBridge0.conf.default.backend: ros2
transport.TopicBridge0.conf.default.direction: subscribe
transport.TopicBridge0.conf.default.topic: /measurements
transport.TopicBridge0.conf.default.python: python3
transport.TopicBridge0.conf.default.helper: /path/to/jp.go.aist.rtm.RTC/tools/topic_bridge.py
transport.TopicBridge0.conf.default.depth: 10
transport.TopicBridge0.conf.default.reliability: reliable
transport.TopicBridge0.conf.default.domain: 0
```

```text
java -cp <classpath> jp.go.aist.rtm.RTC.bridge.TimedLongTopicBridge -f rtc.conf
```

ROS を使う場合は、対象の ROS 環境からマネージャーを起動します。ROS 2 と DDS では `domain` および `reliable` / `best_effort` を指定できます。`depth` はキューに保持するサンプル数です。Java 側のキューが満杯の場合は古いサンプルを破棄します。設定変更は次回のアクティブ化で反映されます。対応データ型は上表の範囲です。

### シミュレーターの同期ステップとイベント入力

`exec_cxt.periodic.type: SimulatorExecutionContext` を設定すると、実行コンテキストは外部からの CORBA `tick()` 呼び出しごとに同期実行し、設定された実行周期の残り時間を待ってから戻ります。RTC ごとに選ぶ場合は `execution_contexts: SimulatorExecutionContext` を指定します。アクティブ化、非アクティブ化、リセットでは次の `tick()` を待たずに状態遷移を処理します。

`EventInPort` はデータポートで受け取ったサンプルをイベントとしてキューに入れます。コネクタ名、またはコネクタプロパティの `fsm_event_name` / `dataport.fsm_event_name` が登録名と一致するとイベントになります。例では `TimedLong` のデコーダーを登録し、RTC の `onExecute` などから `dispatchEvents()` を呼び出します。

```java
EventInPort events = new EventInPort("events");
events.bindEvent0("start", this::handleStart);
events.bindEvent1("sample", this::handleSample, RTC.TimedLongHelper::read);
addInPort("events", events);
// RTC の実行コールバック内
events.dispatchEvents();
```

既定のイベントキュー容量は 8 件です。満杯になると新しいイベントを破棄します。

### CSP のイベントポート

`CSPEventPort` を RTC の `addPort()` で登録し、コネクタに `dataport.fsm_event_name` を設定します。`bindEvent0` で引数なし、`bindEvent1` で CDR デコーダーを使うイベントを登録できます。`readEvent(timeoutMillis)` は受信したイベントを呼び出し、`CSPManager` の選択結果からは `dispatchEvent()` で呼び出せます。受信側のバイト順はコネクタの `dataport.serializer.cdr.endian` で指定します。既存の Java CSP ポートと同様に各ポートは1接続に対応します。

通常の `InPort` と `OutPort` も、`dataport.interface_type=csp_channel` と `dataport.dataflow_type=duplex` を指定したコネクタを作れます。コネクタ ID を `getCspInput(id)` / `getCspOutput(id)` に渡すと、待ち合わせ用の CSP エンドポイントを取得できます。送受信はそのエンドポイントの `readCdr` / `writeCdr`、または `CSPManager` を使います。

### 複合 RTC のグループ並列実行

所有 RTC の `execution_contexts` に `MultilayerCompositeEC`、`conf.default.members` に `Sensor0,Filter0|Controller0` のように参加 RTC を設定します。カンマで区切った RTC は同じスレッドで順次実行し、縦棒で区切ったグループは並列に実行します。所有 RTC の実行後にグループを起動し、すべてのグループの実行が終わってから次の周期に進みます。設定する RTC は同じマネージャー上で先に生成し、実行コンテキストへ参加させます。グループ指定は実行コンテキストのバインド時に読み取ります。

グループに複合 RTC を指定すると、その RTC が所有する SDO Organization をたどり、末端の RTC を同じグループに割り当てます。同じ RTC が複数の経路から参照される場合は最初の割り当てを使います。

### OpenDDS の Java バインディング

`opendds` インターフェースは OpenDDS の JNI バインディングを使う別 JVM に、`TimedLong` の値とタイムスタンプを渡します。OpenDDS の Java バインディングと生成済みの型のクラスパスを、OpenRTM 本体とは別に管理します。

OpenDDS を Java バインディング付きでビルドし、`jp.go.aist.rtm.RTC/tools/opendds` で次の手順を実行します。

1. `$ACE_ROOT/bin/generate_export_file.pl OpenRtmDdsTypes > OpenRtmDdsTypes_Export.h` でエクスポートヘッダーを生成します。
2. `$ACE_ROOT/bin/mwc.pl -type gnuace` でビルドファイルを生成して `make` を実行します。Windows ではセットアップ済みの OpenDDS 環境で `mwc.pl -type vs2022` と MSBuild を使います。
3. OpenDDS の Java ライブラリと生成した `OpenRtmDdsTypes.jar` をクラスパスに指定し、`javac` で `OpenRtmDdsEndpoint.java` をコンパイルします。生成した型ライブラリと OpenDDS のネイティブライブラリを `PATH` または `LD_LIBRARY_PATH` に追加します。
4. マネージャー起動時に `-Dopenrtm.opendds.classpath=<エンドポイントのクラスとOpenDDS関連JAR>` と `-Dopenrtm.opendds.config=<rtps.iniのパス>` を指定します。必要なら `-Dopenrtm.opendds.java=<javaのパス>` でエンドポイント用の JVM を選びます。

コネクタの設定には既存のトピック連携と同じ `topic.name`、`topic.domain`、`topic.depth`、`topic.reliability`、`topic.durability` を使い、`interface_type` に `opendds` を指定します。同梱の設定は DDSI-RTPS を使います。SDK の導入と型ライブラリの生成手順は [OpenDDS の Java バインディング資料](https://opendds.readthedocs.io/en/latest-release/devguide/java_bindings.html) を参照してください。

# 貢献方法  
[the contlibute guideline](https://github.com/OpenRTM/OpenRTM-aist-Java/wiki/How-to-Contribute)をお読みください.

- [バグ報告](https://github.com/OpenRTM/OpenRTM-aist-Java/wiki/How-to-Contribute#バグ報告)
- [機能追加の提案](https://github.com/OpenRTM/OpenRTM-aist-Java/wiki/How-to-Contribute#機能追加の提案)
- [問い合わせ](https://github.com/OpenRTM/OpenRTM-aist-Java/wiki/How-to-Contribute#問い合わせ)
- [Pull Request](https://github.com/OpenRTM/OpenRTM-aist-Java/wiki/How-to-Contribute#pull-request)
