# Update the app

If you have Velo v2.9.17 or an earlier build tied to the old private repository, download the first public APK from [Velo's releases](https://github.com/yhzion/velo-android/releases) and install it as an update once. **Do not uninstall the existing app.** An in-place upgrade requires the same package name and signing certificate and a higher version code. If Android rejects the update, stop rather than deleting saved servers, settings, or SSH keys. The public build checks the new repository for subsequent updates.

Open **Settings → About → Updates** to check for new versions or enable update notifications. Stable (the default) offers stable Velo releases only. Preview also includes preview builds; Edge adds experimental builds on top of both. Switching channels never downgrades the installed app.

Background checks run roughly every 12 hours when connected. They never download or install an APK. To update Velo, choose **Download update**, then **Install update**. Velo verifies the APK digest, package, version and signing certificate before installation.

If Android asks whether Velo may install apps from this source, allow it, return to Velo and tap **Install update** again. On Android 12 and later, that tap normally installs the update without a second confirmation. Android 11 still asks you to confirm, as will newer versions if the system requires it.

With **Check for updates automatically** on, Velo also reads the latest Rex Stable from Rex's release list (`https://blob.superlogical.com/api/releases/rex/stable`) when it comes to the foreground, at most every 12 hours, or every 15 minutes after a read that failed. It is one GET with no query, no cookie and the fixed user agent `Velo-Update-Check`: no remote's address or server version is sent. **Settings → Remotes** compares each remote's server with it, and marks one that is older. With the switch off, the list is not read and the Stable read last is kept.
