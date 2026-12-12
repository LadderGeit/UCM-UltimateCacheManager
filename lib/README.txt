Third-party libraries
=====================

The engine uses only the JDK, except for reading a packed revision 241 cache
(Settings > Cache > Game cache, com.ucm.packed.PackedView), which takes these
three:

  runelite-cache-1.13.2.jar                RuneLite's cache library, a build
                                           of its cache module that reads
                                           revision 241                     BSD-2-Clause
  slf4j-api-2.0.17.jar                     the logging API it calls          MIT
  guava-33.4.8-jre.jar                     collections its animation loader
                                           uses                              Apache-2.0

  https://github.com/runelite/runelite/blob/master/LICENSE
  https://www.slf4j.org/license.html
  https://github.com/google/guava/blob/master/LICENSE

All from Maven Central (repo1.maven.org), each checked against the SHA-1 the
repository publishes for it. Their licences are in THIRD-PARTY-NOTICES.md at
the top of the repository.

With no SLF4J provider on the classpath, the library's warnings go nowhere: the
three lines SLF4J prints about that on start are expected.

How they are used: build.bat compiles against lib\*, writes their names into
ucm.jar's manifest Class-Path, and the installer carries them next to ucm.jar.
test.bat puts lib\* on the classpath.

Updating: replace the jars and check each against Maven Central's .sha1
before committing.
