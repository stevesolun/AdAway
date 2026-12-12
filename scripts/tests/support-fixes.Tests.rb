#!/usr/bin/env ruby
# Standalone checks only: temporary output, cached dependencies, no Gradle/device/build writes.
require 'fileutils'
require 'open3'
require 'rexml/document'
require 'tmpdir'
require_relative 'kotlin_fixture'

REPO = File.expand_path('../..', __dir__)
JAVA = ENV.fetch('JAVA_HOME', '/opt/homebrew/opt/openjdk@21')
SDK = ENV.fetch('ANDROID_HOME', File.expand_path('~/.local/android-sdk'))
CACHE = File.expand_path('~/.gradle/caches')
AUDIT_BASELINE = 'd51eb7aea06871c2c6ad2bbedb9ddbaaaca48d77'
abort 'No arguments supported' unless ARGV.empty?

production = %w[
  ui/adware/AdwareFragment.kt ui/adware/AdwareLiveData.kt ui/adware/AdwareViewModel.kt
  ui/adware/AdwareInstall.kt ui/log/LogAdapter.kt ui/log/LogEntry.kt ui/log/LogViewCallback.kt
  ui/log/LogActivity.kt ui/log/LogViewModel.kt ui/log/LogEntrySort.kt
  ui/domainchecker/DomainCheckResult.kt ui/domainchecker/DomainCheckerViewModel.kt
  ui/domainchecker/DomainCheckerFragment.kt ui/domainchecker/DomainNormalizer.kt
  ui/lists/RuleInput.kt util/AppExecutors.kt util/RegexUtils.kt util/SourceHttpPolicy.kt
].map { |p| "app/src/main/kotlin/org/adaway/#{p}" }
list_types = %w[app/src/main/java/org/adaway/db/entity/ListType.java
                app/src/main/kotlin/org/adaway/db/entity/ListType.kt].select { |p| File.file?(File.join(REPO, p)) }
abort 'Expected exactly one ListType source' unless list_types.size == 1
production.concat(list_types)
host_tests = %w[
  ui/adware/AdwareRefreshTest.java ui/adware/AdwarePermissionContractTest.java
  ui/adware/AdwareLiveDataMatcherTest.java ui/adware/AdwareUninstallIntentContractTest.java
  ui/log/LogActionDescriptionTest.java ui/log/LogSortActionContractTest.java ui/log/LogEntrySortTest.java
  ui/domainchecker/DomainCheckerTest.java ui/domainchecker/DomainNormalizerTest.java
  ui/domainchecker/DomainCheckerViewModelAdviceTest.java
].map { |p| "app/src/test/java/org/adaway/#{p}" }
kotlin_tests = %w[
  ui/domainchecker/DomainRuleScopeTest.kt ui/log/LogEntryTest.kt
].map { |p| "app/src/test/kotlin/org/adaway/#{p}" }
android_tests = %w[
  ui/adware/AdwareRefreshInstrumentedTest.java ui/log/LogAdapterActionsInstrumentedTest.java
].map { |p| "app/src/androidTest/java/org/adaway/#{p}" }
test_names = (host_tests + kotlin_tests).map do |p|
  p.sub(%r{\Aapp/src/test/(?:java|kotlin)/}, '').delete_suffix(File.extname(p)).tr('/', '.')
end

android_jar = File.join(SDK, 'platforms/android-36/android.jar')
image = Dir[File.join(CACHE, '9.5.1/transforms/*/transformed/output/jdkImage')].first
app_classes = File.join(REPO, 'app/build/intermediates/javac/debug/compileDebugJavaWithJavac/classes')
kotlin_classes = File.join(REPO, 'app/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes')
test_classes = File.join(REPO, 'app/build/intermediates/javac/debugAndroidTest/compileDebugAndroidTestJavaWithJavac/classes')
r_jar = File.join(REPO, 'app/build/intermediates/compile_and_runtime_r_class_jar/debug/processDebugResources/R.jar')
[android_jar, image, app_classes, kotlin_classes, test_classes, r_jar].each do |p|
  abort "Missing cached compile input: #{p.inspect}" unless p && File.exist?(p)
end
dependencies = Dir[File.join(CACHE, '9.5.1/transforms/*/transformed/**/classes.jar')].sort +
               Dir[File.join(CACHE, 'modules-2/files-2.1/**/*.jar')].sort
# KotlinFixture supplies the pinned stdlib. Do not put older compiler/runtime jars ahead of it.
dependencies.reject! { |p| p.include?('/org.jetbrains.kotlin/') }
jars = [android_jar, kotlin_classes, app_classes, test_classes, r_jar, *dependencies]

def run!(*command)
  abort "Command failed: #{command.first}" unless system(*command)
end

Dir.chdir(REPO) do
  Dir.mktmpdir('adaway-support-fixes-') do |tmp|
    write = lambda do |path, contents|
      destination = File.join(tmp, path)
      FileUtils.mkdir_p(File.dirname(destination))
      File.write(destination, contents)
      destination
    end

    # New string IDs have not been linked by main yet. Check every symbol against real
    # cached R fields or current XML, then provide temporary IDs for API/host compilation.
    resources = Hash.new { |h, k| h[k] = [] }
    (production + host_tests + kotlin_tests + android_tests).each do |path|
      # Framework and Material resources are supplied by android.jar and the linked R jar.
      File.read(path).scan(/(?<!android\.)(?<!com\.google\.android\.material\.)\bR\.(\w+)\.(\w+)/) do |type, name|
        resources[type] << name
      end
    end
    strings = REXML::Document.new(File.read('app/src/main/res/values/strings_log.xml'))
    new_strings = %w[log_remove_blocked_entry log_remove_allowed_entry log_remove_redirected_entry]
    new_strings.each do |name|
      matches = strings.get_elements('resources/string').select { |e| e.attributes['name'] == name }
      abort "Missing/duplicate/empty string #{name}" unless matches.size == 1 && !matches[0].text.to_s.empty?
    end
    next_id = 0x7f010000
    r_body = resources.map do |type, names|
      existing, status = Open3.capture2(File.join(JAVA, 'bin/javap'), '-classpath', r_jar,
                                       "org.adaway.R$#{type}")
      abort "Unable to inspect cached R.#{type}" unless status.success?
      fields = names.uniq.map do |name|
        unless existing.match?(/\bint #{Regexp.escape(name)};/) ||
               (type == 'string' && new_strings.include?(name))
          abort "Unknown resource: R.#{type}.#{name}"
        end
        next_id += 1
        "public static final int #{name} = #{next_id};"
      end.join("\n")
      "public static final class #{type} {\n#{fields}\n}"
    end.join("\n")
    src = File.join(tmp, 'source')
    r_source = write.call('source/org/adaway/R.java', "package org.adaway; public final class R {\n#{r_body}\n}\n")

    copied_production = production.map { |p| write.call("source/#{p}", File.read(p)) }
    kotlin_tests.each { |p| write.call("source/#{p}", File.read(p)) }
    java_sources = [r_source, *copied_production.grep(/\.java\z/)]
    harness = write.call('SupportTestRunner.java', <<~JAVA)
      import org.junit.runner.JUnitCore;
      import org.junit.runner.Result;
      import org.junit.runner.notification.Failure;
      public final class SupportTestRunner {
        public static void main(String[] names) throws Exception {
          Class<?>[] classes = new Class<?>[names.length];
          for (int i = 0; i < names.length; i++) classes[i] = Class.forName(names[i]);
          Result result = new JUnitCore().run(classes);
          java.util.Set<String> actual = new java.util.TreeSet<>();
          for (Failure failure : result.getFailures()) {
            actual.add(failure.getDescription().getMethodName());
            System.out.println(failure.getTrace());
          }
          String wanted = System.getProperty("adaway.expectedFailures", "");
          java.util.Set<String> expected = new java.util.TreeSet<>();
          if (!wanted.isEmpty()) expected.addAll(java.util.Arrays.asList(wanted.split(",")));
          System.out.println("Executed=" + result.getRunCount() + " failures="
              + result.getFailureCount() + " skipped=" + result.getIgnoreCount()
              + (wanted.isEmpty() ? "" : " (negative control; expected " + expected + ")"));
          if (!actual.equals(expected) || result.getFailureCount() != expected.size()) System.exit(1);
        }
      }
    JAVA
    host_output = File.join(tmp, 'host-classes')
    api_output = File.join(tmp, 'android-api-classes')
    kotlin_output = File.join(tmp, 'kotlin-classes')
    FileUtils.mkdir_p([host_output, api_output, kotlin_output])
    puts 'HOST: compiling real source against cached dependencies; temporary checked R IDs only.'
    KotlinFixture.compile(REPO, JAVA, src, kotlin_output, jars)
    classpath = [kotlin_output, *jars].join(File::PATH_SEPARATOR)
    run!(File.join(JAVA, 'bin/javac'), '--release', '21', '-proc:none', '-cp', classpath,
         '-d', host_output, *java_sources, harness, *host_tests)
    runtime = [host_output, classpath].join(File::PATH_SEPARATOR)
    run!(File.join(JAVA, 'bin/java'), '-cp', runtime, 'SupportTestRunner', *test_names)

    puts 'ANDROID API: type-checking production plus host and instrumentation tests; not executing Android.'
    run!(File.join(JAVA, 'bin/javac'), '-source', '21', '-target', '21', '--system', image,
         '-proc:none', '-cp', classpath, '-d', api_output, *java_sources,
         *host_tests, *android_tests)

    puts 'NEGATIVE CONTROL: baseline XML must fail the permission and initial-label assertions.'
    baseline = File.join(tmp, 'baseline')
    %w[app/src/main/AndroidManifest.xml app/src/debug/AndroidManifest.xml
       app/src/directRelease/AndroidManifest.xml app/src/main/res/layout/log_entry.xml
       app/build.gradle].each do |p|
      text, status = Open3.capture2('git', 'show', "#{AUDIT_BASELINE}:#{p}")
      abort "Cannot read baseline #{p}" unless status.success?
      write.call("baseline/#{p}", text)
    end
    expected = %w[mainManifestRequestsOnlyNormalUninstallPermissionWithoutSdkCap
                  initialLayoutDescriptionsAgreeWithAllowAndRedirectActions].join(',')
    run!(File.join(JAVA, 'bin/java'), "-Dadaway.repo=#{baseline}",
         "-Dadaway.expectedFailures=#{expected}", '-cp', runtime, 'SupportTestRunner',
         'org.adaway.ui.adware.AdwarePermissionContractTest',
         'org.adaway.ui.log.LogActionDescriptionTest')

    puts 'NEGATIVE CONTROL: removing only the generation check must fail three stale-result tests.'
    data_path = copied_production.find { |p| p.end_with?('/AdwareLiveData.kt') }
    data = File.read(data_path)
    guard = 'if (generation == scanGeneration)'
    abort 'Generation guard missing/ambiguous' unless data.scan(guard).size == 1
    write.call('negative/AdwareLiveData.kt', data.sub(guard, 'if (true)'))
    negative_output = File.join(tmp, 'negative-classes')
    FileUtils.mkdir_p(negative_output)
    KotlinFixture.compile(REPO, JAVA, File.join(tmp, 'negative'), negative_output,
                          [host_output, kotlin_output, *jars])
    negative_runtime = [negative_output, runtime].join(File::PATH_SEPARATOR)
    expected = %w[olderWorkerCannotReplaceNewerCompletedScan
                  newRequestInvalidatesOldMainDeliveryBeforeNewScanCompletes
                  delayedOldMainDeliveryCannotOverwritePublishedNewResult].join(',')
    run!(File.join(JAVA, 'bin/java'), "-Dadaway.expectedFailures=#{expected}", '-cp', negative_runtime,
         'SupportTestRunner', 'org.adaway.ui.adware.AdwareRefreshTest')
    puts 'PASS: host regressions, Android API compilation, and both negative controls.'
    puts 'No resource linking, Gradle, emulator, adb, system uninstall, or Android runtime execution.'
  end
end
