# Compile the production Kotlin against the same platform doubles as the Java
# fixtures. Use the project's cached Gradle distribution, not a global kotlinc.
module KotlinFixture
  def self.compile(repo, java_home, src, classes, jars)
    sources = Dir[File.join(src, '**/*.kt')]
    return if sources.empty?

    properties = File.read(File.join(repo, 'gradle/wrapper/gradle-wrapper.properties'))
    distribution = properties[%r{^distributionUrl=.*/(gradle-[\d.]+-bin)\.zip$}, 1]
    abort 'Cannot identify pinned Gradle distribution' unless distribution
    cache = ENV.fetch('GRADLE_USER_HOME', File.expand_path('~/.gradle'))
    lib = Dir[File.join(cache, 'wrapper/dists', distribution, '*',
                        distribution.delete_suffix('-bin'), 'lib')].first
    abort 'Run ./gradlew --version first to cache the wrapper distribution' unless lib
    stdlib = Dir[File.join(lib, 'kotlin-stdlib-*.jar')].first
    abort 'No Kotlin runtime in Gradle distribution' unless stdlib
    jars << stdlib
    command = [File.join(java_home, 'bin/java'), '-cp', File.join(lib, '*'),
               'org.jetbrains.kotlin.cli.jvm.K2JVMCompiler', '-no-stdlib', '-no-reflect',
               '-jvm-target', '21', '-classpath', jars.join(File::PATH_SEPARATOR),
               '-d', classes, *sources, *Dir[File.join(src, '**/*.java')]]
    abort 'Kotlin fixture compilation failed' unless system(*command)
  end
end
