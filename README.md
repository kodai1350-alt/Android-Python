# Node.js の部品置き場

Python Runner のビルドが取りに来る、Node.js の部品だけを置くブランチです。消さないでください。

- 中身は [Termux](https://packages.termux.dev/) の arm64 パッケージ（nodejs-lts、npm、openssl、libicu、libsqlite、c-ares、zlib、libc++）です。
- Termux は古い版を消すので、ここに残しています。
- 作り方と元のパッケージ名は、アプリ側のブランチの `tools/node_bundle.py` にあります。
- 各部品のライセンスは、それぞれの配布元のものに従います。
