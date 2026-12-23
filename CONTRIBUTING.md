# Contributing to DiPlay for Camry

Thanks for helping. One idea per pull request keeps review fast.

**Quick path:** search → branch from `main` → code and test → open a pull request → wait for CI and review.

Write issues and comments in Simplified Chinese. Commit messages and pull request titles may use Chinese or English.

This repository focuses on the **eighth-generation facelift Camry A-navigation head unit** (the head unit has the in-car WeChat app). Other vehicles and head units are not supported targets; see the [README](README.md). Keep upstream-compatible changes separate from Camry-specific adaptations.

## 1. Before you code

1. Search the [issues](https://github.com/ppxpp/DiPlay-for-Camry/issues) and [open pull requests](https://github.com/ppxpp/DiPlay-for-Camry/pulls). Join an existing thread instead of opening a duplicate.
2. Report bugs with the [BUG template](https://github.com/ppxpp/DiPlay-for-Camry/issues/new?template=bug.yml). Use the in-app “一键反馈” first and include the feedback number and fault photos.
3. For a large feature, an upstream merge, or a Camry adaptation change, open an issue first and describe the affected connection mode and firmware.
4. Test while parked. Remove hotspot passwords, signing files and personal data before uploading anything.

| Topic | Where |
|------|--------|
| User installation and usage | [README.md](README.md) |
| Camry adaptation rules | [AGENTS.md](AGENTS.md) |
| Build and check commands | [docs/BUILD.md](docs/BUILD.md), [AGENTS.md](AGENTS.md) |
| CI (tests, lint, debug builds) | [`.github/workflows/android.yml`](.github/workflows/android.yml) |

## 2. Branch and commits

Branch from the latest `main` in your fork. A name such as `fix/wifi-reconnect` or `feature/070-fix` is enough.

- Say in the subject what changes, and in the body why.
- Reference an issue with `Refs #123` when one exists.
- Do not commit secrets, diagnostic reports, APKs, planning notes or large images.

## 3. What makes a change easy to merge

- **Checks:** run the relevant Gradle or adaptation check before opening the pull request, and say what was not tested.
- **Camry first:** do not regress the Camry head-unit adaptation, Pioneer/LwIP/Bluetooth/hotspot paths, or wired/wireless connection behavior.
- **Upstream changes:** keep the upstream change intact when it does not conflict with the adaptation; explain any intentional divergence.
- **Settings:** every new `settings_*` string needs an English base entry and a Simplified Chinese entry in `values-zh-rCN`; a test checks this.
- **Evidence:** say what connection mode and firmware you tested. “Not tested on a car” is a valid answer.

## 4. Open a pull request

Open it against `main` (or the requested feature branch) and fill in the template. Leave **Allow edits by maintainers** on if you want small follow-up fixes on the same branch.
