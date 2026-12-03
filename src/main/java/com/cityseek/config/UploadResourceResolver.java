package com.cityseek.config;

import com.cityseek.mapper.UploadFileMapper;
import org.springframework.core.io.Resource;
import org.springframework.web.servlet.resource.PathResourceResolver;

import java.io.IOException;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;

class UploadResourceResolver extends PathResourceResolver {
    private final UploadFileMapper files;

    UploadResourceResolver(UploadFileMapper files) {
        this.files = files;
    }

    @Override
    protected Resource getResource(String resourcePath, Resource location) throws IOException {
        Resource candidate = super.getResource(resourcePath, location);
        if (candidate == null) {
            return null;
        }
        Path root = location.getFile().toPath().toRealPath();
        Path file;
        try {
            file = candidate.getFile().toPath().toRealPath();
        } catch (NoSuchFileException removedDuringRead) {
            return null;
        }
        if (!file.startsWith(root)) {
            return null;
        }
        // Legacy images supplied alongside the seed data may have no upload row.
        String publicPath = "/blogs/" + root.relativize(file).toString().replace('\\', '/');
        return files.isDeleted(publicPath) ? null : candidate;
    }
}
