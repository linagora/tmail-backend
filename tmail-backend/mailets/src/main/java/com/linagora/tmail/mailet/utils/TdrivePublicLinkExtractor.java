/********************************************************************
 *  As a subpart of Twake Mail, this file is edited by Linagora.    *
 *                                                                  *
 *  https://twake-mail.com/                                         *
 *  https://linagora.com                                            *
 *                                                                  *
 *  This file is subject to The Affero Gnu Public License           *
 *  version 3.                                                      *
 *                                                                  *
 *  https://www.gnu.org/licenses/agpl-3.0.en.html                   *
 *                                                                  *
 *  This program is distributed in the hope that it will be         *
 *  useful, but WITHOUT ANY WARRANTY; without even the implied      *
 *  warranty of MERCHANTABILITY or FITNESS FOR A PARTICULAR         *
 *  PURPOSE. See the GNU Affero General Public License for          *
 *  more details.                                                   *
 ********************************************************************/

package com.linagora.tmail.mailet.utils;

import java.io.IOException;
import java.net.URI;
import java.net.URISyntaxException;
import java.util.List;
import java.util.Optional;
import java.util.function.Predicate;
import java.util.regex.Pattern;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.google.common.annotations.VisibleForTesting;
import com.google.common.base.Splitter;
import com.google.common.primitives.Longs;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader.DownloadFailedException;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader.DownloadedFile;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader.FileTooLargeException;
import com.linagora.tmail.mailet.utils.CalendarAttachmentDownloader.Request;

import reactor.core.publisher.Mono;

/**
 * Resolves the public share links of Twake Drive (cozy-stack), such as
 * <code>https://alice-drive.example.com/public?sharecode=Hf1RZvUBDDH8</code>, which serve the HTML page of the drive
 * application, not the shared file. Other URLs are downloaded as is.
 *
 * <p>The share code is a bearer token granting read access to a single file or directory, through the API of the
 * cozy-stack of its owner, served on the host of the drive application without its <code>-drive</code> suffix
 * (flat subdomains: <code>alice.example.com</code>). That origin, chosen by whoever wrote the calendar, must be allowed
 * as well (SSRF):</p>
 * <ol>
 *     <li><code>GET /permissions/self</code>: the shared file, which must be a single <code>io.cozy.files</code></li>
 *     <li><code>GET /files/{id}</code>: its type, name and size</li>
 *     <li>a file is downloaded with <code>GET /files/download/{id}</code> (refused upfront when larger than the
 *     maximum size); a directory is downloaded as a zip archive, created with <code>POST /files/archive</code> and
 *     downloaded from the link it returns, on the same host.</li>
 * </ol>
 * <p>Any unexpected response (revoked or password protected share, several shared files...) fails the download.</p>
 */
public final class TdrivePublicLinkExtractor implements AttachmentExtractor {
    private static final ObjectMapper OBJECT_MAPPER = new ObjectMapper();
    // Bounds the JSON responses of the cozy-stack API (permissions, file metadata, archive link)
    private static final long MAX_METADATA_SIZE = 1024 * 1024;
    private static final String PUBLIC_PATH = "/public";
    private static final String SHARECODE_PARAMETER = "sharecode=";
    // Short share codes, or JWT ones (base64url segments separated by dots)
    private static final Pattern SHARECODE = Pattern.compile("[A-Za-z0-9._-]{1,2048}");
    private static final Pattern FILE_ID = Pattern.compile("[A-Za-z0-9-]{1,128}");
    private static final String DRIVE_SUFFIX = "-drive";
    private static final String FILES_DOCTYPE = "io.cozy.files";
    private static final String ARCHIVE_PATH_PREFIX = "/files/archive/";
    private static final String FILE = "file";
    private static final String DIRECTORY = "directory";

    /**
     * A public share link: the API of the cozy-stack serving the share, and the share code.
     */
    @VisibleForTesting
    record PublicLink(URI stack, String sharecode) {
        Request request(String path) {
            return Request.get(stack.resolve(path)).withBearerToken(sharecode);
        }
    }

    private record SharedFile(String id, String type, String name, Optional<Long> size) {
    }

    private final CalendarAttachmentDownloader downloader;
    private final Predicate<URI> isAllowed;

    /**
     * @param isAllowed whether the cozy-stack API of a public link may be called
     */
    public TdrivePublicLinkExtractor(CalendarAttachmentDownloader downloader, Predicate<URI> isAllowed) {
        this.downloader = downloader;
        this.isAllowed = isAllowed;
    }

    @Override
    public Mono<DownloadedFile> extract(URI uri, long maxSize) {
        return publicLink(uri)
            .map(link -> extractAllowed(link, maxSize))
            .orElseGet(() -> downloader.download(uri, maxSize));
    }

    private Mono<DownloadedFile> extractAllowed(PublicLink link, long maxSize) {
        if (!isAllowed.test(link.stack())) {
            return Mono.error(new DownloadFailedException("Drive API origin not allowed: " + link.stack()));
        }
        return extract(link, maxSize);
    }

    @VisibleForTesting
    static Optional<PublicLink> publicLink(URI uri) {
        return Optional.of(uri)
            .filter(link -> PUBLIC_PATH.equals(link.getRawPath()))
            .flatMap(TdrivePublicLinkExtractor::sharecode)
            .flatMap(sharecode -> stack(uri).map(stack -> new PublicLink(stack, sharecode)));
    }

    private static Optional<String> sharecode(URI uri) {
        List<String> sharecodes = Optional.ofNullable(uri.getRawQuery()).stream()
            .flatMap(query -> Splitter.on('&').splitToStream(query))
            .filter(parameter -> parameter.startsWith(SHARECODE_PARAMETER))
            .map(parameter -> parameter.substring(SHARECODE_PARAMETER.length()))
            .toList();
        return Optional.of(sharecodes)
            .filter(values -> values.size() == 1)
            .map(List::getFirst)
            .filter(sharecode -> SHARECODE.matcher(sharecode).matches());
    }

    /**
     * Flat subdomains: the drive application of the <code>alice.example.com</code> instance is served on
     * <code>alice-drive.example.com</code>.
     */
    private static Optional<URI> stack(URI drive) {
        String port = drive.getPort() < 0 ? "" : ":" + drive.getPort();
        return Optional.ofNullable(drive.getHost())
            .filter(host -> host.indexOf('.') > 0)
            .flatMap(host -> stackHost(host.substring(0, host.indexOf('.')))
                .map(label -> URI.create(drive.getScheme() + "://" + label + host.substring(host.indexOf('.')) + port + "/")));
    }

    private static Optional<String> stackHost(String driveLabel) {
        return Optional.of(driveLabel)
            .filter(label -> label.endsWith(DRIVE_SUFFIX) && label.length() > DRIVE_SUFFIX.length())
            .map(label -> label.substring(0, label.length() - DRIVE_SUFFIX.length()));
    }

    private Mono<DownloadedFile> extract(PublicLink link, long maxSize) {
        return json(link.request("permissions/self"))
            .map(TdrivePublicLinkExtractor::sharedFileId)
            .flatMap(id -> json(link.request("files/" + id)).map(metadata -> sharedFile(id, metadata)))
            .flatMap(file -> download(link, file, maxSize));
    }

    private Mono<JsonNode> json(Request request) {
        return downloader.download(request, MAX_METADATA_SIZE)
            .map(TdrivePublicLinkExtractor::parse);
    }

    private static JsonNode parse(DownloadedFile file) {
        try {
            return OBJECT_MAPPER.readTree(file.content());
        } catch (IOException e) {
            throw new DownloadFailedException("Invalid JSON response");
        }
    }

    @VisibleForTesting
    static String sharedFileId(JsonNode permission) {
        return Optional.of(permission.path("data").path("attributes"))
            .filter(attributes -> "share".equals(attributes.path("type").asText()))
            .flatMap(attributes -> single(attributes.path("permissions"), JsonNode::isObject))
            .filter(rule -> FILES_DOCTYPE.equals(rule.path("type").asText()))
            .flatMap(rule -> single(rule.path("values"), JsonNode::isArray))
            .filter(JsonNode::isTextual)
            .map(JsonNode::asText)
            .filter(id -> FILE_ID.matcher(id).matches())
            .orElseThrow(() -> new DownloadFailedException("Not a single shared file"));
    }

    /**
     * The only element of a JSON array, or the only value of a JSON object, of the expected kind.
     */
    private static Optional<JsonNode> single(JsonNode container, Predicate<JsonNode> expectedKind) {
        return Optional.of(container)
            .filter(expectedKind)
            .filter(node -> node.size() == 1)
            .map(node -> node.elements().next());
    }

    private static SharedFile sharedFile(String id, JsonNode metadata) {
        JsonNode attributes = metadata.path("data").path("attributes");
        return new SharedFile(id, attributes.path("type").asText(), attributes.path("name").asText(),
            Optional.ofNullable(Longs.tryParse(attributes.path("size").asText())));
    }

    private Mono<DownloadedFile> download(PublicLink link, SharedFile file, long maxSize) {
        return switch (file.type()) {
            case FILE -> downloadFile(link, file, maxSize);
            case DIRECTORY -> downloadArchive(link, file, maxSize);
            default -> Mono.error(new DownloadFailedException("Unexpected shared file type"));
        };
    }

    private Mono<DownloadedFile> downloadFile(PublicLink link, SharedFile file, long maxSize) {
        if (file.size().filter(size -> size > maxSize).isPresent()) {
            return Mono.error(new FileTooLargeException(maxSize));
        }
        return downloader.download(link.request("files/download/" + file.id()), maxSize);
    }

    /**
     * Directories are downloaded as a zip archive, through a temporary link the cozy-stack creates.
     */
    private Mono<DownloadedFile> downloadArchive(PublicLink link, SharedFile directory, long maxSize) {
        return json(link.request("files/archive").withJsonBody(archiveRequest(directory)))
            .map(archive -> archiveLink(link, archive))
            .flatMap(archiveLink -> downloader.download(archiveLink, maxSize));
    }

    private static String archiveRequest(SharedFile directory) {
        ObjectNode request = OBJECT_MAPPER.createObjectNode();
        ObjectNode attributes = request.putObject("data")
            .put("type", "io.cozy.archives")
            .putObject("attributes")
            .put("name", directory.name());
        attributes.putArray("ids").add(directory.id());
        return request.toString();
    }

    /**
     * The archive link, which must stay on the cozy-stack host, below the archives path.
     */
    @VisibleForTesting
    static URI archiveLink(PublicLink link, JsonNode archive) {
        return relativeUri(archive.path("links").path("related").asText())
            .filter(path -> path.getRawPath().startsWith(ARCHIVE_PATH_PREFIX) && hasNoDotSegment(path))
            .map(path -> link.stack().resolve(path))
            .orElseThrow(() -> new DownloadFailedException("Unexpected archive link"));
    }

    private static Optional<URI> relativeUri(String value) {
        try {
            return Optional.of(new URI(value))
                .filter(uri -> uri.getScheme() == null && uri.getRawAuthority() == null);
        } catch (URISyntaxException e) {
            return Optional.empty();
        }
    }

    private static boolean hasNoDotSegment(URI path) {
        return Splitter.on('/').splitToStream(path.getPath())
            .noneMatch(segment -> segment.equals(".") || segment.equals(".."));
    }
}
