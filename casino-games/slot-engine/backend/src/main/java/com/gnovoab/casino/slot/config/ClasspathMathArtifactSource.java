package com.gnovoab.casino.slot.config;

import com.gnovoab.casino.slot.math.config.MathArtifactResource;
import com.gnovoab.casino.slot.math.config.MathArtifactSource;
import com.gnovoab.casino.slot.math.config.MathValidationException;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import org.springframework.core.io.ClassPathResource;
import org.springframework.core.io.Resource;
import org.springframework.core.io.ResourceLoader;
import org.springframework.core.io.support.PathMatchingResourcePatternResolver;
import org.springframework.core.io.support.ResourcePatternResolver;

/** Loads math artifacts from the runtime classpath ({@code slots/...}). */
public class ClasspathMathArtifactSource implements MathArtifactSource {

  private static final String GAMES_PATTERN = "classpath*:slots/games/*.json";
  private static final String MATH_ROOT = "slots/math/";
  private static final String VERIFICATION_ROOT = "slots/verification/";

  private final ResourcePatternResolver resolver;

  public ClasspathMathArtifactSource(ResourceLoader resourceLoader) {
    this.resolver = new PathMatchingResourcePatternResolver(resourceLoader);
  }

  @Override
  public List<MathArtifactResource> gameDescriptors() {
    Resource[] resources;
    try {
      resources = resolver.getResources(GAMES_PATTERN);
    } catch (IOException ex) {
      throw new IllegalStateException("Unable to scan classpath game descriptors", ex);
    }
    List<MathArtifactResource> descriptors = new ArrayList<>(resources.length);
    for (Resource resource : resources) {
      String filename = resource.getFilename();
      if (filename == null) {
        throw new IllegalStateException("Game descriptor resource has no filename");
      }
      String path = "slots/games/" + filename;
      descriptors.add(new MathArtifactResource(path, readBytes(path, resource)));
    }
    return descriptors;
  }

  @Override
  public Optional<MathArtifactResource> mathPack(String mathModelId, String version) {
    return readOptional(MATH_ROOT + mathModelId + "/" + version + ".json");
  }

  @Override
  public Optional<MathArtifactResource> verificationReport(String mathModelId, String version) {
    return readOptional(VERIFICATION_ROOT + mathModelId + "/" + version + ".json");
  }

  private Optional<MathArtifactResource> readOptional(String path) {
    ClassPathResource resource = new ClassPathResource(path);
    if (!resource.exists()) {
      return Optional.empty();
    }
    return Optional.of(new MathArtifactResource(path, readBytes(path, resource)));
  }

  private static byte[] readBytes(String path, Resource resource) {
    try {
      return resource.getInputStream().readAllBytes();
    } catch (IOException ex) {
      throw new MathValidationException(
          path, "$", "unable to read classpath resource: " + ex.getMessage(), ex);
    }
  }
}
