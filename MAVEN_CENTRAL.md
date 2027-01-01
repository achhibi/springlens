# 📦 Publishing to Maven Central

This guide explains how to publish SpringLens to Maven Central Repository via Sonatype OSSRH.

## Prerequisites

1. **Sonatype OSSRH Account** (free)
2. **GPG Key** for signing artifacts
3. **GitHub Secrets** configured

---

## Step 1: Create Sonatype OSSRH Account

### 1.1 Create Account
1. Go to https://issues.sonatype.org/
2. Click **Sign Up**
3. Create account and verify email

### 1.2 Create Project Ticket
1. Click **Create Issue**
2. Choose Project: **Community Managed Open Source Projects (OSSRH)**
3. Issue Type: **New Project**
4. Fill form:
   - **Summary**: SpringLens MCP Server for Spring Boot Application Analysis
   - **GroupId**: dev.springlens
   - **Project URL**: https://github.com/achhibi/springlens
   - **SCM URL**: https://github.com/achhibi/springlens.git
   - **License**: MIT
   - **Description**: Local, read-only MCP server for Spring Boot diagnostics

5. Submit ticket
6. Wait for Sonatype approval (usually 2-3 business days)
7. Comment will say: "**You have been added to the dev.springlens project**"

---

## Step 2: Create and Export GPG Key

### 2.1 Generate GPG Key (if you don't have one)

```bash
gpg --gen-key
# Follow prompts:
# - Real name: Your Name
# - Email: your.email@example.com
# - Passphrase: strong_passphrase_here
```

### 2.2 List your keys

```bash
gpg --list-keys
# Output:
# pub   rsa4096 2025-01-01 [SC] [expires: 2027-01-01]
#       ABCD1234567890ABCD1234567890ABCD12345678
# uid           [ultimate] Your Name <your.email@example.com>
```

### 2.3 Export Private Key (for GitHub Secrets)

```bash
gpg --export-secret-keys ABCD1234567890ABCD1234567890ABCD12345678 | base64 > gpg-secret-key.txt
# This creates a base64-encoded private key
```

### 2.4 Publish your public key

```bash
gpg --send-keys ABCD1234567890ABCD1234567890ABCD12345678 --keyserver keyserver.ubuntu.com
# or
gpg --keyserver keys.openpgp.org --send-key ABCD1234567890ABCD1234567890ABCD12345678
```

---

## Step 3: Configure GitHub Secrets

Go to: **Settings → Secrets and variables → Actions → New repository secret**

Add these secrets:

### Secret 1: `SONATYPE_USERNAME`
```
Value: Your Sonatype OSSRH username
```

### Secret 2: `SONATYPE_PASSWORD`
```
Value: Your Sonatype OSSRH password
```

### Secret 3: `GPG_PRIVATE_KEY`
```
Value: (paste content of gpg-secret-key.txt)
```

### Secret 4: `GPG_PASSPHRASE`
```
Value: Your GPG passphrase (the one you created in Step 2.1)
```

---

## Step 4: Publish a Release

### 4.1 Create Release via GitHub Actions

1. Go to **GitHub → Actions**
2. Click **"Create Release"**
3. Click **"Run workflow"**
4. Enter:
   - **Version**: 0.3.0 (without "v" prefix)
   - **Description**: Release notes here

5. Click **"Run workflow"**
6. Wait 2-3 minutes for release to be created

### 4.2 Publish to Maven Central

1. Go to **GitHub → Actions**
2. Click **"Publish to Maven Central"**
3. Click **"Run workflow"**
4. Enter:
   - **Version**: 0.3.0 (same as release)

5. Click **"Run workflow"**
6. Wait 5-10 minutes for publish to complete

---

## Step 5: Verify on Maven Central

### After ~5-10 minutes:

1. Check Sonatype OSSRH Nexus: https://s01.oss.sonatype.org/
   - Login with your Sonatype credentials
   - Click **Staging Repositories**
   - Find your repository (dev-springlens-XXXX)
   - Click **Close** then **Release**

2. After ~30 minutes, check Maven Central:
   - https://mvnrepository.com/artifact/dev.springlens/springlens/0.3.0
   - https://central.sonatype.com/artifact/dev.springlens/springlens

### Users can now use:
```xml
<dependency>
  <groupId>dev.springlens</groupId>
  <artifactId>springlens</artifactId>
  <version>0.3.0</version>
</dependency>
```

---

## Troubleshooting

### "Invalid GPG passphrase"
- Verify passphrase matches exactly
- Ensure key was created with same email as Sonatype account

### "Invalid credentials"
- Check Sonatype username/password
- Ensure account was approved (check Sonatype ticket)

### "Staging repository creation failed"
- Wait for Sonatype OSSRH approval (2-3 business days)
- Verify GroupId matches approved ticket

### "400 Bad Request"
- Verify pom.xml has correct metadata:
  - `<name>` (project name)
  - `<description>` (project description)
  - `<url>` (project website)
  - `<licenses>` (MIT license)
  - `<scm>` (GitHub URL)
  - `<developers>` (your info)

---

## Automation

Once configured, release process is simple:

```
1. Click "Create Release" → Run workflow → Enter version & notes
   ↓
2. GitHub creates release + tag
   ↓
3. Click "Publish to Maven Central" → Run workflow → Enter version
   ↓
4. Artifacts signed and uploaded to Sonatype OSSRH
   ↓
5. After ~30 min, available on Maven Central
```

---

## Add to pom.xml (Already Done)

The pom.xml already includes:
- `<distributionManagement>` pointing to Sonatype OSSRH
- GPG plugin for signing
- Javadoc & sources JARs

---

## References

- Sonatype OSSRH Guide: https://central.sonatype.org/
- Maven Signing Plugin: https://maven.apache.org/plugins/maven-gpg-plugin/
- GPG Key Setup: https://gnupg.org/
- Maven Central Search: https://mvnrepository.com/

---

## Support

For issues, see:
- Sonatype Support: https://issues.sonatype.org/
- SpringLens Issues: https://github.com/achhibi/springlens/issues
