# What published versions are built with (see docs/releasing.md). Once a version is out, Package and Certificate can't
# change any more: Android would take the next version for another app, or refuse to install it over the old one.
@{
    # The app's package name
    Package = 'io.github.elrn3.iwannaopen'

    # The project's page. The app opens its releases and issues.
    ProjectPage = 'https://github.com/Elrn3/IWannaOpen'

    # The SHA-256 fingerprint of the signing key's certificate, as make-release-key.ps1 shows it
    Certificate = 'F6:57:7B:9F:D9:E6:E6:6E:3B:3A:F2:AD:D9:30:EA:05:66:A9:CB:28:3B:83:FC:04:5B:80:30:26:F4:D9:9B:DA'
}
