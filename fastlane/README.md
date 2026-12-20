fastlane documentation
----

# Installation

Make sure you have the latest version of the Xcode command line tools installed:

```sh
xcode-select --install
```

For _fastlane_ installation instructions, see [Installing _fastlane_](https://docs.fastlane.tools/#installing-fastlane)

# Available Actions

## Android

### android validate_key

```sh
[bundle exec] fastlane android validate_key
```

Check that the service-account key can reach the Play Console

### android submit_review

```sh
[bundle exec] fastlane android submit_review
```

Send the changes waiting in the Play Console for review (when the console's button does nothing)

### android tracks

```sh
[bundle exec] fastlane android tracks
```

List every track (phone, Wear OS, Automotive OS) with its releases, version codes and status; changes nothing

### android listing

```sh
[bundle exec] fastlane android listing
```

Upload texts, graphics and screenshots of the store listing (languages:/except: choose languages, publish:true applies)

### android texts

```sh
[bundle exec] fastlane android texts
```

Upload only the texts of the store listing (languages:/except: choose languages, publish:true applies)

### android graphics

```sh
[bundle exec] fastlane android graphics
```

Upload only icon and feature graphic (languages:/except: choose languages, publish:true applies)

### android screenshots

```sh
[bundle exec] fastlane android screenshots
```

Upload only the screenshots: phone, tablets, watch (languages:/except: choose languages, publish:true applies)

### android internal

```sh
[bundle exec] fastlane android internal
```

Release the phone, watch and car bundles to the internal testing tracks (add publish:true to really release them)

----

This README.md is auto-generated and will be re-generated every time [_fastlane_](https://fastlane.tools) is run.

More information about _fastlane_ can be found on [fastlane.tools](https://fastlane.tools).

The documentation of _fastlane_ can be found on [docs.fastlane.tools](https://docs.fastlane.tools).
