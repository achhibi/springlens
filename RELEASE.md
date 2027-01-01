# 🚀 Release Process

## How to Create a Release

### Prerequisites
- Commit all changes to `main`
- Update version in `springlens/pom.xml` and `springlens-sample/pom.xml` (optional but recommended)
- Update `CHANGELOG.md` with release notes (if you have one)

### Steps to Release

#### 1. Create a Git Tag
```bash
git tag -a v0.2.0 -m "Release v0.2.0: Add Oracle support and performance improvements"
```

Format: `v<MAJOR>.<MINOR>.<PATCH>`
- `v0.1.0` — Initial release
- `v0.2.0` — Feature release (minor)
- `v0.1.1` — Patch release (bug fixes)
- `v1.0.0` — Major release (breaking changes)

#### 2. Push the Tag to GitHub
```bash
git push origin v0.2.0
```

#### 3. GitHub Actions Automatically
✅ Builds the project
✅ Packages JAR files
✅ Generates changelog from commits
✅ Creates GitHub Release
✅ Uploads artifacts (springlens.jar, springlens-sample.jar)

### Verify Release

1. Go to **https://github.com/achhibi/springlens/releases**
2. Check the latest release:
   - ✅ Version matches tag (v0.2.0)
   - ✅ Both JARs are downloadable
   - ✅ Changelog is populated
   - ✅ Release description is clear

---

## Release Workflow Details

### Trigger
- Pushing a tag matching `v[0-9]+.[0-9]+.[0-9]+` to `main`

### What Happens
1. **Build** — Compile both projects with Maven
2. **Package** — Create executable JARs
3. **Changelog** — Extract git commits since last tag
4. **Release** — Create GitHub release with:
   - Tag name
   - Changelog
   - Download links
   - Security notes
   - Documentation links
5. **Artifacts** — Attach 2 JAR files

### Release Notes Template
The workflow automatically generates:
```markdown
## 🚀 Release SpringLensMCP v0.2.0

### 📦 Artifacts
- **springlens.jar** — MCP Server (ready to use)
- **springlens-sample.jar** — Sample Spring Boot Application

### 📋 Changelog
[Auto-generated from commits]

### 🔧 How to Use
[Quick start instructions]

### 📚 Documentation
[Links to README, CONTRIBUTING, TOOLS]

### 🔒 Security
[Security guarantees]

### 📊 Test Results
[CI/CD status]
```

---

## Version Numbering (Semantic Versioning)

```
v<MAJOR>.<MINOR>.<PATCH>

MAJOR: Breaking changes (1.0.0 → 2.0.0)
MINOR: New features, backward compatible (0.1.0 → 0.2.0)
PATCH: Bug fixes only (0.1.0 → 0.1.1)
```

### Examples
| Version | Reason | When |
|---------|--------|------|
| v0.1.0 | Initial release | Day 1 |
| v0.1.1 | Security patch | ASAP if critical |
| v0.2.0 | Add Oracle support | After testing |
| v0.3.0 | Add MariaDB support | Q2 2025 |
| v1.0.0 | Production ready | H2 2025 |

---

## Release Checklist

Before creating a tag:
- [ ] All tests pass locally: `mvn test`
- [ ] Javadoc generates without warnings: `mvn javadoc:javadoc`
- [ ] No System.out or printStackTrace: `grep -r "System.out\|printStackTrace" src/main`
- [ ] CONTRIBUTING.md is up-to-date
- [ ] README.md mentions new features (if any)
- [ ] No sensitive data in commits

After release:
- [ ] Visit GitHub Releases page
- [ ] Download JAR and test locally
- [ ] Verify release notes are clear
- [ ] Announce release (optional: Twitter, Slack, Discord)

---

## Troubleshooting

### Release workflow failed
1. Check GitHub Actions logs: https://github.com/achhibi/springlens/actions
2. Common issues:
   - Tag format wrong (must be `v0.0.0`)
   - Build failed (run `mvn test` locally)
   - No permissions (use personal access token)

### Re-run failed release
```bash
# Delete the tag locally
git tag -d v0.2.0

# Delete from GitHub
git push origin :refs/tags/v0.2.0

# Fix the issue and try again
git tag -a v0.2.0 -m "Release v0.2.0: [reason]"
git push origin v0.2.0
```

### Manually create release (if workflow fails)
1. Go to https://github.com/achhibi/springlens/releases
2. Click **Draft a new release**
3. Select your tag (v0.2.0)
4. Add title and description
5. Upload JAR files manually
6. Click **Publish release**

---

## FAQ

**Q: Can I delete a release?**
A: Yes, click the **Delete** button on the release page. This deletes only the release, not the tag.

**Q: Can I re-release the same version?**
A: No, GitHub prevents duplicate releases. Either delete and recreate, or use a new version (v0.2.1).

**Q: Should I create a release for every commit?**
A: No, release only stable, tested versions. Typically every 1-3 months.

**Q: Can contributors create releases?**
A: Only maintainers with push access. Contributors submit PRs, maintainers release when ready.

---

## Next Steps

1. ✅ Workflow is ready (this file)
2. 📝 Create first release: `git tag -a v0.1.0 -m "Initial release"`
3. 🚀 Push tag: `git push origin v0.1.0`
4. 📦 Download JAR from https://github.com/achhibi/springlens/releases
5. 📢 Announce the release!

---

**Questions?** Check [CONTRIBUTING.md](CONTRIBUTING.md) or open a GitHub Discussion.
