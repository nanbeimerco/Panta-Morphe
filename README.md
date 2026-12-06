# Panta-Morphe

**PixelBoard + Mozkey / Zenz 日本語入力エンジン 統合 Morphe パッチ**（公式 Gboard 向け）

> [!IMPORTANT]
> 本リポジトリおよび GitHub Releases では、**改変済み Gboard APK や Google 独自のバイナリは一切配布しません**。  
> ユーザー自身の端末上（Morphe Manager）で、公式 Gboard APK に本パッチを適用して利用します。

---

## 主な特徴

- **PixelBoard の全機能**: AI Writing Tools、Advanced Voice Typing（Rambler）、Material 3 Expressive、拡張クリップボード履歴、署名チェックバイパス
- **Mozkey + Zenz 日本語変換エンジン**: ライブ変換・文節編集バー（SegmentStrip）・SoftCommit・端末内 Zenz ニューラル変換（`llama.cpp`）
- **軽量なパッチ本体（約 7 MB）**:
  - 実行バイナリ（strip 済み `libmozkey.so` / `libzenz.so`）のみ `.mpp` 経由で APK 内 `lib/arm64-v8a/` に配置（Android 10〜16 の SELinux W^X 制約に完全準拠）
  - 重い辞書データ **`mozc.data`（約 19 MB）** と AI モデル **`zenz-v3.2-small-Q5_K_M.gguf`（約 74 MB）** は GitHub Releases に分離配置し、アプリ内「Mozkey 設定」からワンタップ取得（SHA-256 検証付き）またはローカルファイル（SAF）取り込みが可能
- **完全共存パッケージ (`dev.mozkey.panta.gboard`)**: 公式 Gboard（`com.google.android.inputmethod.latin`）・本家 PixelBoard・他バージョンの Panta と競合せず共存可能
- **Science テーマ動的生成**: ユーザーの Gboard 内 Blue テーマからパッチ適用時に Science Tokyo パレットのテーマを動的生成

---

## 導入手順（Morphe Manager）

### 1. パッチの適用
1. **Morphe Manager** を開き、カスタムパッチソース（Custom Source）に以下を登録します：
   ```text
   https://raw.githubusercontent.com/nanbeimerco/Panta-Morphe/main/patches-bundle.json
   ```
   （または [GitHub Releases](https://github.com/nanbeimerco/Panta-Morphe/releases/latest) から `Panta-Morphe.mpp` を直接読み込みます）
2. 対象となる公式 Gboard APK（推奨: `18.6.3.1002251336-release-arm64-v8a`）を選択します。
3. 適用したいパッチを選択します（既定ですべて ON）：
   - `Advanced Voice Typing`
   - `AI Writing Tools`
   - `Add Gboard Signature Bypass`
   - `Package Rename`（既定パッケージ: `dev.mozkey.panta.gboard` / 表示名: `Panta`）
   - `Mozkey Japanese Engine`
   - `Panta Science Theme`
   - `Panta Branding`
4. パッチ適用を実行し、生成された APK を端末にインストールします。

### 2. 初回セットアップ（辞書・Zenz モデルの導入）
1. 端末の「設定」→「キーボード」で **Panta** を有効化します。
2. Panta の設定画面 → **「Mozkey 設定」** を開きます。
3. 最上部の **「データ管理（辞書・AI モデル）」** から以下を導入します：
   - **Mozkey 変換辞書 (`mozc.data`, 約 19 MB)**: 「GitHub Releases からダウンロード」をタップ（または Releases から手動保存したファイルを SAF で選択）
   - **Zenz AI 変換モデル (`zenz.gguf`, 約 74 MB・任意)**: AI 変換補正を使う場合のみ同様にダウンロードまたは SAF で選択

> [!NOTE]
> `mozc.data` 未導入の間も、キーボード自体は Gboard 標準日本語エンジンへ安全にフォールバックして動作します。

---

## ソースからのビルド

1. ネイティブライブラリ（`libmozkey.so`, `libzenz.so`）を以下へ配置します：
   ```text
   patches/src/main/resources/panta/libs/arm64-v8a/libmozkey.so
   patches/src/main/resources/panta/libs/arm64-v8a/libzenz.so
   ```
2. GitHub Packages（`app.morphe.patches`）参照のため、`gradle.properties` または環境変数に `GITHUB_ACTOR` / `GITHUB_TOKEN`（`read:packages` 権限）を設定します。
3. ビルドおよびテストを実行します：
   ```bash
   ./gradlew :patches:buildAndroid :patches:test :patches:generatePatchesList
   ```
   生成物: `patches/build/libs/patches-<version>.mpp`

---

## ライセンス・謝辞

- 本プロジェクトは **GNU General Public License v3.0** ([LICENSE](LICENSE)) の下で公開されています。
- サードパーティコンポーネント（PixelBoard、Mozkey / Mozc、`llama.cpp`、Zenz モデル、Lucide アイコン）の帰属表示は [THIRD_PARTY_NOTICES.md](THIRD_PARTY_NOTICES.md) を参照してください。
