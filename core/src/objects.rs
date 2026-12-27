//! Social objects about places, built and validated by `pubky-social-specs`.
//!
//! Ids, paths and validation all come from the specs crate; nothing here hashes or encodes
//! an id by hand. Every builder normalises the place first (see [`crate::place`]).

use pubky_social_specs::traits::{HasIdPath, HashId, Validatable};
use pubky_social_specs::{
    CreatedBookmark, PUB_CTX, ParsedUri, PostEnvelope, PubkyId, PubkySocialAttachment,
    PubkySocialBookmark, PubkySocialCollectionContent, PubkySocialCollectionItem, PubkySocialFile,
    PubkySocialPost, PubkySocialPostKind, PubkySocialTag, Resource, Root, VALIDATION_LIMITS,
    bookmark_target, bookmark_uri_builder, create_bookmark, essence, file_uri_builder,
    post_uri_builder, social_path, tag_uri_builder,
};

use crate::error::CoreError;
use crate::place::{may_be_map_place, normalize_place_uri};

/// A JSON object ready to PUT: its id, storage path, `pubky://` URI and body.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct BuiltObject {
    /// The object id: a tag's hash id, a post's timestamp id, a bookmark's filename.
    pub id: String,
    /// For posts: the id of this version (`editId`). Equal to `id` for a new post.
    pub edit_id: Option<String>,
    /// Storage path on the author's homeserver, e.g. `/pub/social/v1/tags/{id}.json`.
    pub path: String,
    /// The object's URI. For posts this is the versionless post reference.
    pub uri: String,
    /// The JSON body.
    pub json: String,
}

/// An uploaded file's address.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct BuiltFile {
    /// Content hash id of the bytes.
    pub id: String,
    /// Storage path, `/pub/social/v1/files/{id}.{ext}`.
    pub path: String,
    /// `pubky://` URI used as the post attachment.
    pub uri: String,
    /// The MIME type detected from the bytes.
    pub mime_type: String,
}

/// One entry of a list (collection post).
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct CollectionItem {
    pub uri: String,
    pub note: Option<String>,
}

/// A change to a list.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Enum)]
pub enum CollectionEdit {
    /// Add a place; a place already in the list is left as it is.
    Add { place: String, note: Option<String> },
    /// Remove a place; a place not in the list is a no-op.
    Remove { place: String },
    /// Add several places in order; places already in the list are skipped, and if adding the new
    /// ones would exceed the collection limit, the whole edit is refused before any write.
    AddMany { places: Vec<String> },
    /// Remove several places; places not in the list are ignored.
    RemoveMany { places: Vec<String> },
    /// Revise title, description, place order and/or per-place notes on the newest version.
    /// Places added concurrently on another device (absent from `order`) are kept at the end, and
    /// non-place items keep their slots.
    Revise {
        name: Option<String>,
        set_description: bool,
        description: Option<String>,
        set_cover_image: bool,
        cover_image: Option<String>,
        order: Option<Vec<String>>,
        notes: Vec<CollectionItem>,
    },
}

pub(crate) fn validation(e: String) -> CoreError {
    CoreError::validation(e)
}

pub(crate) fn owner_id(author: &str) -> Result<PubkyId, CoreError> {
    PubkyId::try_from(author).map_err(|e| CoreError::validation(format!("author: {e}")))
}

fn to_json<T: serde::Serialize>(value: &T) -> Result<String, CoreError> {
    serde_json::to_string(value).map_err(|e| CoreError::internal(format!("JSON: {e}")))
}

// --- Tags -------------------------------------------------------------------------------

pub(crate) fn tag_object(place: &str, label: &str) -> Result<(PubkySocialTag, String), CoreError> {
    let target = normalize_place_uri(place.to_string())?;
    let tag = PubkySocialTag::new(target, label.to_string());
    let id = tag.create_id();
    tag.validate(Some(&id), &PUB_CTX).map_err(validation)?;
    Ok((tag, id))
}

fn built_tag(author: &str, tag: &PubkySocialTag, id: String) -> Result<BuiltObject, CoreError> {
    Ok(BuiltObject {
        path: PubkySocialTag::create_path(&id),
        uri: tag_uri_builder(author.to_string(), id.clone()),
        json: to_json(tag)?,
        id,
        edit_id: None,
    })
}

/// A tag `label` on a place: `/pub/social/v1/tags/{HashId(place:label)}.json`. The label is
/// trimmed and ASCII-lowercased; 1 to 20 characters, no whitespace, `:` or `,`.
#[uniffi::export]
pub fn build_tag(author: String, place: String, label: String) -> Result<BuiltObject, CoreError> {
    owner_id(&author)?;
    let (tag, id) = tag_object(&place, &label)?;
    built_tag(&author, &tag, id)
}

/// The tag to store over whatever is at its path, keeping unknown members of a stored copy.
/// The flag is `false` when the stored tag is already this tag (skip the write); the object
/// is then the stored one.
pub(crate) fn merge_tag(
    author: &str,
    fresh: PubkySocialTag,
    id: String,
    existing: Option<&[u8]>,
) -> Result<(BuiltObject, bool), CoreError> {
    let stored = existing.and_then(|bytes| serde_json::from_slice::<PubkySocialTag>(bytes).ok());
    let Some(stored) = stored else {
        return Ok((built_tag(author, &fresh, id)?, true));
    };
    if stored.uri == fresh.uri
        && stored.label == fresh.label
        && stored.validate(Some(&id), &PUB_CTX).is_ok()
    {
        return Ok((built_tag(author, &stored, id)?, false));
    }
    let merged = PubkySocialTag {
        extra: stored.extra,
        ..fresh.clone()
    };
    let chosen = if merged.validate(Some(&id), &PUB_CTX).is_ok() {
        merged
    } else {
        fresh
    };
    Ok((built_tag(author, &chosen, id)?, true))
}

// --- Posts ------------------------------------------------------------------------------

fn built_post(
    author: &str,
    post: &PubkySocialPost,
    id: String,
    edit_id: String,
    path: String,
) -> Result<BuiltObject, CoreError> {
    Ok(BuiltObject {
        uri: post_uri_builder(author.to_string(), id.clone()),
        json: to_json(post)?,
        id,
        edit_id: Some(edit_id),
        path,
    })
}

fn mint_new_post(author: &str, post: &PubkySocialPost) -> Result<BuiltObject, CoreError> {
    mint_new_post_in(Root::Pub, author, post)
}

fn mint_new_post_in(
    root: Root,
    author: &str,
    post: &PubkySocialPost,
) -> Result<BuiltObject, CoreError> {
    let owner = owner_id(author)?;
    let minted = post
        .create_version(root, &owner, None)
        .map_err(validation)?;
    let mut built = built_post(author, post, minted.id, minted.edit_id, minted.path)?;
    built.uri = post_uri_in(root, author, &built.id);
    Ok(built)
}

/// The versionless reference of a post: `pubky://{author}/{pub|priv}/social/v1/posts/{id}`.
pub(crate) fn post_uri_in(root: Root, author: &str, post_id: &str) -> String {
    match root {
        Root::Pub => post_uri_builder(author.to_string(), post_id.to_string()),
        Root::Priv => format!(
            "pubky://{author}{}",
            social_path(Root::Priv, &format!("posts/{post_id}"))
        ),
    }
}

/// `/priv/...` for a private object, `/pub/...` otherwise.
pub(crate) fn root_of(private: bool) -> Root {
    if private { Root::Priv } else { Root::Pub }
}

/// A review: a public `note` post whose `parent` is the place.
#[uniffi::export]
pub fn build_review(author: String, place: String, text: String) -> Result<BuiltObject, CoreError> {
    let target = normalize_place_uri(place)?;
    let post = PubkySocialPost::new(text, PubkySocialPostKind::Note, Some(target), None, vec![]);
    mint_new_post(&author, &post)
}

/// The image types a photo may have. HEIC/HEIF is not in the specs' frozen MIME map.
const PHOTO_TYPES: [&str; 3] = ["image/jpeg", "image/png", "image/webp"];

/// The image type the bytes start with, or why they are refused.
fn sniff_photo(bytes: &[u8]) -> Result<&'static str, CoreError> {
    if bytes.starts_with(&[0xFF, 0xD8, 0xFF]) {
        return Ok("image/jpeg");
    }
    if bytes.starts_with(&[0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A]) {
        return Ok("image/png");
    }
    if bytes.len() >= 12 && &bytes[..4] == b"RIFF" && &bytes[8..12] == b"WEBP" {
        return Ok("image/webp");
    }
    if bytes.len() >= 12 && &bytes[4..8] == b"ftyp" {
        let brand = &bytes[8..12];
        if [
            b"heic", b"heix", b"hevc", b"hevx", b"heim", b"heis", b"mif1", b"msf1",
        ]
        .iter()
        .any(|b| brand == *b)
        {
            return Err(heic_error());
        }
    }
    Err(CoreError::validation(
        "unsupported photo format: use JPEG, PNG or WebP",
    ))
}

fn heic_error() -> CoreError {
    CoreError::validation("HEIC/HEIF photos are not supported: convert to JPEG or WebP first")
}

/// The file object of a photo under `root`: `/{pub|priv}/social/v1/files/{blake3}.{jpg|png|webp}`.
/// The type is detected from the bytes and must match `mime_type`; HEIC is refused. Strip EXIF before.
pub(crate) fn photo_file_in(
    root: Root,
    author: &str,
    bytes: Vec<u8>,
    mime_type: &str,
) -> Result<(BuiltFile, Vec<u8>), CoreError> {
    owner_id(author)?;
    let declared = essence(mime_type)
        .ok_or_else(|| CoreError::validation(format!("not a MIME type: {mime_type}")))?;
    if declared == "image/heic"
        || declared == "image/heif"
        || declared.starts_with("image/heic-")
        || declared.starts_with("image/heif-")
    {
        return Err(heic_error());
    }
    let detected = sniff_photo(&bytes)?;
    if declared != detected {
        return Err(CoreError::validation(format!(
            "photo is {detected} but was declared as {declared}"
        )));
    }
    debug_assert!(PHOTO_TYPES.contains(&detected));
    let created = PubkySocialFile::create_file(bytes, detected, root).map_err(validation)?;
    let filename = created
        .path
        .rsplit('/')
        .next()
        .unwrap_or_default()
        .to_string();
    let uri = match root {
        Root::Pub => file_uri_builder(author.to_string(), filename),
        Root::Priv => format!("pubky://{author}{}", created.path),
    };
    let file = BuiltFile {
        uri,
        id: created.id,
        path: created.path,
        mime_type: detected.to_string(),
    };
    Ok((file, created.file.0))
}

/// The file object of a photo: `/pub/social/v1/files/{blake3}.{jpg|png|webp}`. The type is
/// detected from the bytes and must match `mime_type`; HEIC is refused. Strip EXIF before.
pub(crate) fn photo_file(
    author: &str,
    bytes: Vec<u8>,
    mime_type: &str,
) -> Result<(BuiltFile, Vec<u8>), CoreError> {
    photo_file_in(Root::Pub, author, bytes, mime_type)
}

/// The address a collection cover photo will be uploaded to: `/pub/social/v1/files/<hash>.<ext>`
/// when public, or `/priv/pubky.maps/covers/<hash>.<ext>` inside [`crate::auth::APP_PRIVATE_DIR`]
/// when `private` (so existing sign-ins work without asking for `/priv/social/v1/files/`).
#[uniffi::export]
pub fn build_collection_cover_file(
    author: String,
    image: Vec<u8>,
    mime_type: String,
    private: bool,
) -> Result<BuiltFile, CoreError> {
    let (mut file, _) = photo_file_in(root_of(private), &author, image, &mime_type)?;
    if private {
        let filename = file.path.rsplit('/').next().unwrap_or_default().to_string();
        file.path = format!("{}covers/{filename}", crate::auth::APP_PRIVATE_DIR);
        file.uri = format!("pubky://{author}{}", file.path);
    }
    Ok(file)
}

/// The address a photo will be uploaded to (no bytes are kept).
#[uniffi::export]
pub fn build_photo_file(
    author: String,
    image: Vec<u8>,
    mime_type: String,
) -> Result<BuiltFile, CoreError> {
    photo_file(&author, image, &mime_type).map(|(file, _)| file)
}

/// One attached photo in a place's `image` post: its uploaded `pubky://` file URI and optional alt text.
#[derive(Debug, Clone, PartialEq, Eq, uniffi::Record)]
pub struct PhotoAttachment {
    pub file_uri: String,
    pub alt: Option<String>,
}

/// Maximum number of photo attachments one post holds, from `pubky-social-specs`.
#[uniffi::export]
pub fn max_post_attachments() -> u32 {
    VALIDATION_LIMITS.post_attachments_max_count as u32
}

/// Photos of a place: one `image` post with `embed` = the place and all uploaded files as
/// attachments (up to [`max_post_attachments`]). Upload every file before writing the post.
#[uniffi::export]
pub fn build_photo_post(
    author: String,
    place: String,
    attachments: Vec<PhotoAttachment>,
    caption: Option<String>,
) -> Result<BuiltObject, CoreError> {
    if attachments.is_empty() {
        return Err(CoreError::validation(
            "a photo post needs at least one photo",
        ));
    }
    let target = normalize_place_uri(place)?;
    let attachments = attachments
        .into_iter()
        .map(|item| PubkySocialAttachment::new(item.file_uri, item.alt, None))
        .collect();
    let post = PubkySocialPost::new(
        caption.unwrap_or_default(),
        PubkySocialPostKind::Image,
        None,
        Some(target),
        attachments,
    );
    mint_new_post(&author, &post)
}

// --- Lists ------------------------------------------------------------------------------

fn list_full_error() -> CoreError {
    CoreError::validation(format!(
        "a collection holds at most {} places",
        VALIDATION_LIMITS.collection_items_max_count
    ))
}

fn collection_post(content: &PubkySocialCollectionContent) -> Result<PubkySocialPost, CoreError> {
    if content.items.len() > VALIDATION_LIMITS.collection_items_max_count {
        return Err(list_full_error());
    }
    Ok(PubkySocialPost::new(
        to_json(content)?,
        PubkySocialPostKind::Collection,
        None,
        None,
        vec![],
    ))
}

/// A public list: a `collection` post with up to 100 items.
#[uniffi::export]
pub fn build_collection(
    author: String,
    name: String,
    description: Option<String>,
    items: Vec<CollectionItem>,
) -> Result<BuiltObject, CoreError> {
    build_collection_in(Root::Pub, author, name, description, items)
}

/// A list, public under `/pub` or with `private` under `/priv` (the same object; `/priv` is
/// alpha and readable by the homeserver operator). Its id is minted now, so the app can queue
/// it and send it later to the same path.
#[uniffi::export]
pub fn build_list(
    author: String,
    name: String,
    description: Option<String>,
    items: Vec<CollectionItem>,
    private: bool,
) -> Result<BuiltObject, CoreError> {
    build_collection_in(root_of(private), author, name, description, items)
}

/// A list under `root`: `/pub` (public) or `/priv` (private, the same object; `/priv` is
/// alpha and readable by the homeserver operator).
pub(crate) fn build_collection_in(
    root: Root,
    author: String,
    name: String,
    description: Option<String>,
    items: Vec<CollectionItem>,
) -> Result<BuiltObject, CoreError> {
    let items = items
        .into_iter()
        .map(|item| {
            Ok(PubkySocialCollectionItem::new(
                normalize_place_uri(item.uri)?,
                item.note,
            ))
        })
        .collect::<Result<Vec<_>, CoreError>>()?;
    let content = PubkySocialCollectionContent {
        name,
        description,
        items,
        cover_image: None,
        layout: None,
        extra: Default::default(),
    };
    mint_new_post_in(root, &author, &collection_post(&content)?)
}

/// `/{pub|priv}/social/v1/posts/{id}/`, the folder holding every version of a post.
pub(crate) fn post_versions_dir(root: Root, post_id: &str) -> Result<String, CoreError> {
    pubky_social_specs::validate_timestamp_id_format(post_id).map_err(validation)?;
    Ok(social_path(root, &format!("posts/{post_id}/")))
}

/// The post id of a post folder path (`/{root}/social/v1/posts/{id}/`), if it is one.
pub(crate) fn post_folder_id(root: Root, path: &str) -> Option<String> {
    let prefix = social_path(root, "posts/");
    let id = path.strip_prefix(&prefix)?.strip_suffix('/')?;
    pubky_social_specs::validate_timestamp_id_format(id).ok()?;
    Some(id.to_string())
}

/// A stored list read back: its name, description and items, or `None` when the post is
/// not a list (or not readable as one).
pub(crate) fn collection_of(post_json: &str) -> Option<PubkySocialCollectionContent> {
    let post: PubkySocialPost = serde_json::from_str(post_json).ok()?;
    if post.kind != PubkySocialPostKind::Collection {
        return None;
    }
    serde_json::from_str(&post.content).ok()
}

/// A user's `note` or `image` post about a place, read back from a stored version.
pub(crate) struct ScannedPlacePost {
    pub place: String,
    pub kind: String,
    pub content: String,
    pub at: i64,
    pub attachments: Vec<String>,
    pub attachment_alts: Vec<Option<String>>,
}

/// Reads a stored `note` or `image` post if its `parent` or `embed` is a place on a map
/// ([`may_be_map_place`]). `None` for other post kinds or non-place posts.
pub(crate) fn place_post_of(id: &str, post_json: &str) -> Option<ScannedPlacePost> {
    let post: PubkySocialPost = serde_json::from_str(post_json).ok()?;
    let (kind, primary, secondary) = match post.kind {
        PubkySocialPostKind::Note => ("note", post.parent.as_deref(), post.embed.as_deref()),
        PubkySocialPostKind::Image => ("image", post.embed.as_deref(), post.parent.as_deref()),
        _ => return None,
    };
    let raw_place = [primary, secondary]
        .into_iter()
        .flatten()
        .find(|uri| may_be_map_place(uri))?;
    let place = normalize_place_uri(raw_place.to_string()).ok()?;
    let content = pubky_social_specs::frozen_trim(&post.content).to_string();
    let mut attachments = Vec::with_capacity(post.attachments.len());
    let mut attachment_alts = Vec::with_capacity(post.attachments.len());
    for attachment in post.attachments {
        attachments.push(attachment.uri);
        attachment_alts.push(attachment.alt);
    }
    if kind == "note" && content.is_empty() {
        return None;
    }
    if kind == "image" && attachments.is_empty() && content.is_empty() {
        return None;
    }
    let at = pubky_social_specs::validate_timestamp_id_format(id)
        .ok()
        .map(|us| (us / 1000).max(0))
        .unwrap_or(0);
    Some(ScannedPlacePost {
        place,
        kind: kind.to_string(),
        content,
        at,
        attachments,
        attachment_alts,
    })
}

/// Post id of a public social post URI or path belonging to `author`.
pub(crate) fn own_social_post_id(author: &str, uri: &str) -> Result<String, CoreError> {
    let dir = social_path(Root::Pub, "posts/");
    let prefix = format!("pubky://{author}{dir}");
    let Some(rest) = uri.strip_prefix(&prefix).or_else(|| uri.strip_prefix(&dir)) else {
        return Err(CoreError::validation("not one of your public posts"));
    };
    let id = rest.split('/').next().unwrap_or_default();
    pubky_social_specs::validate_timestamp_id_format(id).map_err(validation)?;
    Ok(id.to_string())
}

/// Current attachments on a stored post JSON (for keeping existing attachments when appending new ones).
pub(crate) fn post_attachments_of(post_json: &str) -> Vec<PhotoAttachment> {
    serde_json::from_str::<PubkySocialPost>(post_json)
        .map(|post| {
            post.attachments
                .into_iter()
                .map(|item| PhotoAttachment {
                    file_uri: item.uri,
                    alt: item.alt,
                })
                .collect()
        })
        .unwrap_or_default()
}

/// Computes the next attachments list for an `image` post edit:
/// - `keep == None` keeps `head` unchanged unless `add` is non-empty, appending new URIs without duplicates.
/// - `keep == Some(kept)` keeps `kept`, preserves any attachment in `head` not in `base` (added concurrently
///   by another app since the client's last scan), and appends `add` without duplicates.
pub(crate) fn merge_post_attachments(
    head: Vec<PhotoAttachment>,
    keep: Option<Vec<PhotoAttachment>>,
    add: Vec<PhotoAttachment>,
    base: Option<Vec<String>>,
) -> Option<Vec<PhotoAttachment>> {
    match keep {
        None if add.is_empty() => None,
        None => {
            let mut combined = head;
            for item in add {
                if !combined
                    .iter()
                    .any(|existing| existing.file_uri == item.file_uri)
                {
                    combined.push(item);
                }
            }
            Some(combined)
        }
        Some(mut combined) => {
            if let Some(base_uris) = base {
                for head_att in head {
                    if !base_uris.iter().any(|b| b == &head_att.file_uri)
                        && !combined.iter().any(|k| k.file_uri == head_att.file_uri)
                        && !add.iter().any(|a| a.file_uri == head_att.file_uri)
                    {
                        combined.push(head_att);
                    }
                }
            }
            for item in add {
                if !combined
                    .iter()
                    .any(|existing| existing.file_uri == item.file_uri)
                {
                    combined.push(item);
                }
            }
            Some(combined)
        }
    }
}

/// A new version of a public `note` or `image` place post with updated `text` and optional
/// `attachments` applied to (`head_edit_id`, `head_json`). `None` when nothing changed. Unknown
/// members of the post and kept attachments, as well as `parent`, `embed` and `lock`, survive.
#[uniffi::export]
pub fn edit_place_post(
    author: String,
    post_id: String,
    head_edit_id: String,
    head_json: String,
    text: String,
    attachments: Option<Vec<PhotoAttachment>>,
) -> Result<Option<BuiltObject>, CoreError> {
    let owner = owner_id(&author)?;
    let head: PubkySocialPost = serde_json::from_str(&head_json)
        .map_err(|e| CoreError::validation(format!("stored post is not a post: {e}")))?;
    let next_content = pubky_social_specs::frozen_trim(&text).to_string();
    let (content, next_attachments) = match head.kind {
        PubkySocialPostKind::Note => {
            if attachments.is_some() {
                return Err(CoreError::validation("a note post cannot have photos"));
            }
            if next_content.is_empty() {
                return Err(CoreError::validation("a note post cannot be empty"));
            }
            if next_content == head.content {
                return Ok(None);
            }
            (next_content, Vec::new())
        }
        PubkySocialPostKind::Image => {
            let updated_attachments = match attachments {
                None => head.attachments.clone(),
                Some(items) => {
                    if items.is_empty() {
                        return Err(CoreError::validation(
                            "a photo post needs at least one photo",
                        ));
                    }
                    items
                        .into_iter()
                        .map(|item| {
                            if let Some(existing) =
                                head.attachments.iter().find(|a| a.uri == item.file_uri)
                            {
                                PubkySocialAttachment {
                                    alt: item.alt,
                                    ..existing.clone()
                                }
                            } else {
                                PubkySocialAttachment::new(item.file_uri, item.alt, None)
                            }
                        })
                        .collect()
                }
            };
            if next_content == head.content && updated_attachments == head.attachments {
                return Ok(None);
            }
            (next_content, updated_attachments)
        }
        ref other => {
            return Err(CoreError::validation(format!(
                "post {post_id} is a {other} post, not a note or image"
            )));
        }
    };
    let post = PostEnvelope {
        content,
        attachments: next_attachments,
        ..head
    };
    let minted = post
        .edit_version(&post_id, &head_edit_id, Root::Pub, &owner, None)
        .map_err(validation)?;
    let mut built = built_post(&author, &post, minted.id, minted.edit_id, minted.path)?;
    built.uri = post_uri_in(Root::Pub, &author, &built.id);
    Ok(Some(built))
}

/// The kind of a stored post, `None` when it is not a post.
pub(crate) fn post_kind_of(post_json: &str) -> Option<PubkySocialPostKind> {
    serde_json::from_str::<PubkySocialPost>(post_json)
        .ok()
        .map(|post| post.kind)
}

/// The `(id, editId)` of a stored post version URI, if it is one.
pub(crate) fn post_version_of(uri: &str) -> Option<(String, String)> {
    match ParsedUri::try_from(uri).ok()?.resource {
        Resource::Post {
            id,
            version: Some(version),
            ..
        } => Some((id, version)),
        _ => None,
    }
}

/// A new version of a list with one edit applied to the newest stored version
/// (`head_edit_id`, `head_json`). `None` when the edit changes nothing. Unknown members of
/// the post, the list and its items are kept.
#[uniffi::export]
pub fn edit_collection(
    author: String,
    post_id: String,
    head_edit_id: String,
    head_json: String,
    edit: CollectionEdit,
) -> Result<Option<BuiltObject>, CoreError> {
    edit_collection_in(Root::Pub, author, post_id, head_edit_id, head_json, edit)
}

/// [`edit_collection`] for a list under `root`.
pub(crate) fn edit_collection_in(
    root: Root,
    author: String,
    post_id: String,
    head_edit_id: String,
    head_json: String,
    edit: CollectionEdit,
) -> Result<Option<BuiltObject>, CoreError> {
    let owner = owner_id(&author)?;
    let head: PubkySocialPost = serde_json::from_str(&head_json)
        .map_err(|e| CoreError::validation(format!("stored collection is not a post: {e}")))?;
    if head.kind != PubkySocialPostKind::Collection {
        return Err(CoreError::validation(format!(
            "post {post_id} is a {} post, not a collection",
            head.kind
        )));
    }
    let mut content: PubkySocialCollectionContent = serde_json::from_str(&head.content)
        .map_err(|e| CoreError::validation(format!("stored collection content: {e}")))?;
    let changed = match edit {
        CollectionEdit::Add { place, note } => {
            let uri = normalize_place_uri(place)?;
            if content.items.iter().any(|item| item.uri == uri) {
                false
            } else {
                if content.items.len() >= VALIDATION_LIMITS.collection_items_max_count {
                    return Err(list_full_error());
                }
                content
                    .items
                    .push(PubkySocialCollectionItem::new(uri, note));
                true
            }
        }
        CollectionEdit::Remove { place } => {
            let normalized = normalize_place_uri(place.clone()).ok();
            let before = content.items.len();
            content
                .items
                .retain(|item| item.uri != place && Some(&item.uri) != normalized.as_ref());
            content.items.len() != before
        }
        CollectionEdit::AddMany { places } => {
            let mut existing: std::collections::HashSet<String> = content
                .items
                .iter()
                .map(|item| {
                    normalize_place_uri(item.uri.clone()).unwrap_or_else(|_| item.uri.clone())
                })
                .collect();
            let mut to_add = Vec::new();
            for place in places {
                let uri = normalize_place_uri(place)?;
                if existing.insert(uri.clone()) {
                    to_add.push(uri);
                }
            }
            if to_add.is_empty() {
                false
            } else {
                let room = VALIDATION_LIMITS
                    .collection_items_max_count
                    .saturating_sub(content.items.len());
                if room == 0 {
                    return Err(list_full_error());
                }
                if to_add.len() > room {
                    return Err(CoreError::validation(format!(
                        "this collection can only fit {room} more {}",
                        if room == 1 { "place" } else { "places" }
                    )));
                }
                content.items.extend(
                    to_add
                        .into_iter()
                        .map(|uri| PubkySocialCollectionItem::new(uri, None)),
                );
                true
            }
        }
        CollectionEdit::RemoveMany { places } => {
            let targets: Vec<(String, Option<String>)> = places
                .into_iter()
                .map(|place| {
                    let normalized = normalize_place_uri(place.clone()).ok();
                    (place, normalized)
                })
                .collect();
            let before = content.items.len();
            content.items.retain(|item| {
                let item_norm = normalize_place_uri(item.uri.clone()).ok();
                !targets.iter().any(|(raw, norm)| {
                    item.uri == *raw
                        || (norm.is_some()
                            && (Some(&item.uri) == norm.as_ref() || item_norm == *norm))
                })
            });
            content.items.len() != before
        }
        CollectionEdit::Revise {
            name,
            set_description,
            description,
            set_cover_image,
            cover_image,
            order,
            notes,
        } => {
            let mut updated = false;
            if let Some(raw_name) = name {
                let trimmed = pubky_social_specs::frozen_trim(&raw_name).to_string();
                if trimmed != content.name {
                    content.name = trimmed;
                    updated = true;
                }
            }
            if set_description {
                let trimmed = description.and_then(|d| {
                    let t = pubky_social_specs::frozen_trim(&d);
                    (!t.is_empty()).then(|| t.to_string())
                });
                if trimmed != content.description {
                    content.description = trimmed;
                    updated = true;
                }
            }
            if set_cover_image {
                let trimmed = cover_image.and_then(|c| {
                    let t = pubky_social_specs::frozen_trim(&c);
                    (!t.is_empty()).then(|| t.to_string())
                });
                if trimmed != content.cover_image {
                    content.cover_image = trimmed;
                    updated = true;
                }
            }
            if let Some(requested) = order {
                let requested_norm = requested
                    .into_iter()
                    .map(normalize_place_uri)
                    .collect::<Result<Vec<_>, _>>()?;
                let place_key = |uri: &str| {
                    normalize_place_uri(uri.to_string()).unwrap_or_else(|_| uri.to_string())
                };
                let mut is_place_slot = Vec::with_capacity(content.items.len());
                let mut buckets: std::collections::HashMap<
                    String,
                    std::collections::VecDeque<PubkySocialCollectionItem>,
                > = std::collections::HashMap::new();
                let mut original_place_keys = Vec::new();
                for item in &content.items {
                    let is_place = may_be_map_place(&item.uri);
                    is_place_slot.push(is_place);
                    if is_place {
                        let key = place_key(&item.uri);
                        original_place_keys.push(key.clone());
                        buckets.entry(key).or_default().push_back(item.clone());
                    }
                }
                let mut reordered_places = Vec::with_capacity(original_place_keys.len());
                for uri in requested_norm {
                    if let Some(item) = buckets.get_mut(&uri).and_then(|q| q.pop_front()) {
                        reordered_places.push(item);
                    }
                }
                for key in original_place_keys {
                    if let Some(item) = buckets.get_mut(&key).and_then(|q| q.pop_front()) {
                        reordered_places.push(item);
                    }
                }
                let mut place_iter = reordered_places.into_iter();
                let mut new_items = Vec::with_capacity(content.items.len());
                for (item, is_place) in content.items.iter().zip(is_place_slot) {
                    if is_place {
                        if let Some(next_place) = place_iter.next() {
                            new_items.push(next_place);
                        }
                    } else {
                        new_items.push(item.clone());
                    }
                }
                if new_items != content.items {
                    content.items = new_items;
                    updated = true;
                }
            }
            for note_item in notes {
                let target = normalize_place_uri(note_item.uri)?;
                let trimmed = note_item.note.and_then(|n| {
                    let t = pubky_social_specs::frozen_trim(&n);
                    (!t.is_empty()).then(|| t.to_string())
                });
                for item in &mut content.items {
                    if (item.uri == target
                        || normalize_place_uri(item.uri.clone()).ok().as_deref()
                            == Some(target.as_str()))
                        && item.note != trimmed
                    {
                        item.note = trimmed.clone();
                        updated = true;
                    }
                }
            }
            updated
        }
    };
    if !changed {
        return Ok(None);
    }
    let post = PostEnvelope {
        content: collection_post(&content)?.content,
        ..head
    };
    let minted = post
        .edit_version(&post_id, &head_edit_id, root, &owner, None)
        .map_err(validation)?;
    let mut built = built_post(&author, &post, minted.id, minted.edit_id, minted.path)?;
    built.uri = post_uri_in(root, &author, &built.id);
    Ok(Some(built))
}

// --- Bookmarks --------------------------------------------------------------------------

fn built_bookmark(author: &str, created: &CreatedBookmark) -> Result<BuiltObject, CoreError> {
    Ok(BuiltObject {
        id: created.filename.clone(),
        edit_id: None,
        path: created.path.clone(),
        uri: bookmark_uri_builder(author.to_string(), created.filename.clone()),
        json: to_json(&created.bookmark)?,
    })
}

pub(crate) fn bookmark_object(place: &str) -> Result<CreatedBookmark, CoreError> {
    let target = normalize_place_uri(place.to_string())?;
    create_bookmark(&target).map_err(validation)
}

/// A private saved place: `/priv/social/v1/bookmarks/{base64url(place)}.json`, or the
/// `~{HashId}.json` form with `target` in the body when the place is over 187 bytes.
#[uniffi::export]
pub fn build_bookmark(author: String, place: String) -> Result<BuiltObject, CoreError> {
    owner_id(&author)?;
    built_bookmark(&author, &bookmark_object(&place)?)
}

/// The bookmark to store over whatever is at its path, keeping unknown members of a stored
/// copy. The flag is `false` when it is already stored (skip the write).
pub(crate) fn merge_bookmark(
    author: &str,
    fresh: CreatedBookmark,
    existing: Option<&[u8]>,
) -> Result<(BuiltObject, bool), CoreError> {
    let stored =
        existing.and_then(|bytes| serde_json::from_slice::<PubkySocialBookmark>(bytes).ok());
    let Some(stored) = stored else {
        return Ok((built_bookmark(author, &fresh)?, true));
    };
    let ctx = pubky_social_specs::ValidationCtx { root: Root::Priv };
    if stored.validate(Some(&fresh.filename), &ctx).is_ok() {
        let kept = CreatedBookmark {
            bookmark: stored,
            ..fresh
        };
        return Ok((built_bookmark(author, &kept)?, false));
    }
    let merged = CreatedBookmark {
        bookmark: PubkySocialBookmark {
            extra: stored.extra,
            ..fresh.bookmark.clone()
        },
        ..fresh.clone()
    };
    let chosen = if merged
        .bookmark
        .validate(Some(&merged.filename), &ctx)
        .is_ok()
    {
        merged
    } else {
        fresh
    };
    Ok((built_bookmark(author, &chosen)?, true))
}

/// The leaf name of a bookmark path without `.json`, if it is a bookmark file.
pub(crate) fn bookmark_filename_of(path: &str) -> Option<&str> {
    path.rsplit('/').next()?.strip_suffix(".json")
}

/// Whether reading this bookmark's target needs its body (the long `~` form).
pub(crate) fn bookmark_needs_body(filename: &str) -> bool {
    filename.starts_with('~')
}

/// The place a stored bookmark points at. `body` is needed only for the `~` form.
pub(crate) fn bookmark_target_of(filename: &str, body: Option<&[u8]>) -> Result<String, CoreError> {
    let content = match body {
        Some(bytes) => serde_json::from_slice::<PubkySocialBookmark>(bytes)
            .map_err(|e| CoreError::validation(format!("bookmark body: {e}")))?,
        None => PubkySocialBookmark::default(),
    };
    bookmark_target(filename, &content).map_err(validation)
}

#[cfg(test)]
mod tests {
    use super::*;
    use pubky_social_specs::traits::TimestampId;

    const AUTHOR: &str = "operrr8wsbpr3ue9d4qj41ge1kcc6r7fdiy6o3ugjrrhi4y77rdo";
    const PLACE: &str = "https://www.openstreetmap.org/node/270803095";

    #[test]
    fn tag_id_and_path_match_the_specs() {
        let built = build_tag(AUTHOR.into(), PLACE.into(), "Cappuccino".into()).unwrap();
        let expected = PubkySocialTag {
            uri: PLACE.into(),
            label: "cappuccino".into(),
            created_at: 0,
            extra: Default::default(),
        };
        assert_eq!(built.id, expected.create_id());
        assert_eq!(built.path, format!("/pub/social/v1/tags/{}.json", built.id));
        assert_eq!(
            built.uri,
            format!("pubky://{AUTHOR}/pub/social/v1/tags/{}.json", built.id)
        );
        let json: serde_json::Value = serde_json::from_str(&built.json).unwrap();
        assert_eq!(json["uri"], PLACE);
        assert_eq!(json["label"], "cappuccino");
        assert!(json["created_at"].as_i64().unwrap() > 0);
        // The stored bytes validate under the id, as an indexer would check them.
        <PubkySocialTag as Validatable>::try_from(built.json.as_bytes(), &built.id, &PUB_CTX)
            .unwrap();
    }

    #[test]
    fn tag_normalises_the_place_first() {
        let a = build_tag(AUTHOR.into(), PLACE.into(), "cafe".into()).unwrap();
        let b = build_tag(
            AUTHOR.into(),
            "https://osm.org/node/270803095/".into(),
            "cafe".into(),
        )
        .unwrap();
        assert_eq!(a.id, b.id);
        let geo = build_tag(
            AUTHOR.into(),
            "geo:47.376871,8.541694".into(),
            "hazard".into(),
        )
        .unwrap();
        let json: serde_json::Value = serde_json::from_str(&geo.json).unwrap();
        assert_eq!(json["uri"], "geo:47.37687,8.54169");
    }

    #[test]
    fn tag_accepts_typed_post_confirmations() {
        let post_uri = format!("pubky://{AUTHOR}/pub/maps/v1/posts/0034GTJ9NFM00");
        for label in ["still-there", "gone"] {
            let built = build_tag(AUTHOR.into(), post_uri.clone(), label.into()).unwrap();
            let json: serde_json::Value = serde_json::from_str(&built.json).unwrap();
            assert_eq!(json["uri"], post_uri);
            assert_eq!(json["label"], label);
            <PubkySocialTag as Validatable>::try_from(built.json.as_bytes(), &built.id, &PUB_CTX)
                .unwrap();
        }
    }

    #[test]
    fn tag_rejects_bad_labels_and_places() {
        for label in ["", "two words", "a:b", "a,b", "abcdefghijklmnopqrstu"] {
            assert!(
                matches!(
                    build_tag(AUTHOR.into(), PLACE.into(), label.into()),
                    Err(CoreError::Validation { .. })
                ),
                "{label:?}"
            );
        }
        assert!(build_tag(AUTHOR.into(), "not a uri".into(), "ok".into()).is_err());
        assert!(build_tag("not-a-key".into(), PLACE.into(), "ok".into()).is_err());
        // 20 characters is the maximum.
        assert!(build_tag(AUTHOR.into(), PLACE.into(), "abcdefghijklmnopqrst".into()).is_ok());
    }

    #[test]
    fn tag_merge_keeps_unknown_members_and_skips_identical_writes() {
        let (fresh, id) = tag_object(PLACE, "cafe").unwrap();
        let mut stored: serde_json::Value = serde_json::to_value(&fresh).unwrap();
        stored["created_at"] = 1_700_000_000_000_000_i64.into();
        let same = serde_json::to_vec(&stored).unwrap();
        let (kept, write) = merge_tag(AUTHOR, fresh.clone(), id.clone(), Some(&same)).unwrap();
        assert!(!write);
        assert!(kept.json.contains("1700000000000000"), "{}", kept.json);

        // A stored copy with another label (written by an older client) under this id is
        // rewritten, and its unknown members survive.
        stored["label"] = "Cafe".into();
        stored["ext"] = serde_json::json!({"app": "other"});
        let other = serde_json::to_vec(&stored).unwrap();
        let (built, write) = merge_tag(AUTHOR, fresh.clone(), id.clone(), Some(&other)).unwrap();
        assert!(write);
        let json: serde_json::Value = serde_json::from_str(&built.json).unwrap();
        assert_eq!(json["ext"]["app"], "other");
        assert_eq!(json["label"], "cafe");

        let (built, write) = merge_tag(AUTHOR, fresh, id, Some(b"not json")).unwrap();
        assert!(write);
        assert!(built.json.contains("\"cafe\""));
    }

    #[test]
    fn review_is_a_note_replying_to_the_place() {
        let built = build_review(AUTHOR.into(), PLACE.into(), " Great coffee. ".into()).unwrap();
        let edit_id = built.edit_id.clone().unwrap();
        assert_eq!(edit_id, built.id);
        assert_eq!(
            built.path,
            format!("/pub/social/v1/posts/{}/{}.json", built.id, built.id)
        );
        assert_eq!(
            built.uri,
            format!("pubky://{AUTHOR}/pub/social/v1/posts/{}", built.id)
        );
        let json: serde_json::Value = serde_json::from_str(&built.json).unwrap();
        assert_eq!(json["kind"], "note");
        assert_eq!(json["parent"], PLACE);
        assert_eq!(json["content"], "Great coffee.");
        assert!(json["embed"].is_null());
        let post: PubkySocialPost = serde_json::from_str(&built.json).unwrap();
        post.validate_id(&built.id).unwrap();
        post.validate(Some(&built.id), &PUB_CTX).unwrap();
        assert_eq!(
            post_version_of(&format!("pubky://{AUTHOR}{}", built.path)),
            Some((built.id.clone(), edit_id))
        );
    }

    #[test]
    fn review_rejects_empty_and_too_long_text() {
        assert!(build_review(AUTHOR.into(), PLACE.into(), "   ".into()).is_err());
        assert!(build_review(AUTHOR.into(), PLACE.into(), "x".repeat(2001)).is_err());
        assert!(build_review(AUTHOR.into(), PLACE.into(), "x".repeat(2000)).is_ok());
    }

    fn jpeg() -> Vec<u8> {
        let mut bytes = vec![0xFF, 0xD8, 0xFF, 0xE0];
        bytes.extend_from_slice(b"JFIF fake jpeg body");
        bytes
    }

    #[test]
    fn photo_file_is_content_addressed() {
        let file = build_photo_file(AUTHOR.into(), jpeg(), "image/jpeg".into()).unwrap();
        let expected = PubkySocialFile(jpeg()).create_id();
        assert_eq!(file.id, expected);
        assert_eq!(file.path, format!("/pub/social/v1/files/{expected}.jpg"));
        assert_eq!(
            file.uri,
            format!("pubky://{AUTHOR}/pub/social/v1/files/{expected}.jpg")
        );
        assert_eq!(file.mime_type, "image/jpeg");

        let mut png = vec![0x89, b'P', b'N', b'G', 0x0D, 0x0A, 0x1A, 0x0A];
        png.extend_from_slice(b"rest");
        let file = build_photo_file(AUTHOR.into(), png, "image/png".into()).unwrap();
        assert!(file.path.ends_with(".png"));

        let mut webp = b"RIFF\x10\x00\x00\x00WEBPVP8 ".to_vec();
        webp.extend_from_slice(b"rest");
        let file = build_photo_file(AUTHOR.into(), webp, "image/webp".into()).unwrap();
        assert!(file.path.ends_with(".webp"));
    }

    #[test]
    fn photo_rejects_heic_and_mismatches() {
        let mut heic = vec![0, 0, 0, 0x18];
        heic.extend_from_slice(b"ftypheic\0\0\0\0mif1heic");
        for mime in ["image/heic", "image/jpeg"] {
            let err = build_photo_file(AUTHOR.into(), heic.clone(), mime.into()).unwrap_err();
            assert!(err.to_string().contains("HEIC"), "{mime}: {err}");
        }
        let err = build_photo_file(AUTHOR.into(), jpeg(), "image/heif".into()).unwrap_err();
        assert!(err.to_string().contains("HEIC"), "{err}");
        assert!(build_photo_file(AUTHOR.into(), jpeg(), "image/png".into()).is_err());
        assert!(
            build_photo_file(AUTHOR.into(), b"GIF89a....".to_vec(), "image/gif".into()).is_err()
        );
        assert!(build_photo_file(AUTHOR.into(), vec![], "image/jpeg".into()).is_err());
    }

    #[test]
    fn photo_post_embeds_the_place() {
        let file = build_photo_file(AUTHOR.into(), jpeg(), "image/jpeg".into()).unwrap();
        let built = build_photo_post(
            AUTHOR.into(),
            "geo:47.37687,8.54169".into(),
            vec![PhotoAttachment {
                file_uri: file.uri.clone(),
                alt: Some("The terrace".into()),
            }],
            None,
        )
        .unwrap();
        let json: serde_json::Value = serde_json::from_str(&built.json).unwrap();
        assert_eq!(json["kind"], "image");
        assert_eq!(json["embed"], "geo:47.37687,8.54169");
        assert!(json["parent"].is_null());
        assert_eq!(json["attachments"][0]["uri"], file.uri);
        assert_eq!(json["attachments"][0]["alt"], "The terrace");
        assert_eq!(json["content"], "");
    }

    #[test]
    fn photo_post_attaches_multiple_photos_up_to_spec_limit() {
        let mut second = jpeg();
        second.extend_from_slice(b"second");
        let f1 = build_photo_file(AUTHOR.into(), jpeg(), "image/jpeg".into()).unwrap();
        let f2 = build_photo_file(AUTHOR.into(), second, "image/jpeg".into()).unwrap();
        let built = build_photo_post(
            AUTHOR.into(),
            "geo:47.37687,8.54169".into(),
            vec![
                PhotoAttachment {
                    file_uri: f1.uri.clone(),
                    alt: Some("Front entrance".into()),
                },
                PhotoAttachment {
                    file_uri: f2.uri.clone(),
                    alt: None,
                },
            ],
            Some("Two views".into()),
        )
        .unwrap();
        let json: serde_json::Value = serde_json::from_str(&built.json).unwrap();
        assert_eq!(json["content"], "Two views");
        assert_eq!(json["attachments"].as_array().unwrap().len(), 2);
        assert_eq!(json["attachments"][0]["uri"], f1.uri);
        assert_eq!(json["attachments"][0]["alt"], "Front entrance");
        assert_eq!(json["attachments"][1]["uri"], f2.uri);
        assert!(json["attachments"][1]["alt"].is_null());

        assert!(
            build_photo_post(AUTHOR.into(), "geo:47.37687,8.54169".into(), vec![], None).is_err()
        );

        let max = max_post_attachments() as usize;
        let at_limit = (0..max)
            .map(|_| PhotoAttachment {
                file_uri: f1.uri.clone(),
                alt: None,
            })
            .collect::<Vec<_>>();
        assert!(
            build_photo_post(
                AUTHOR.into(),
                "geo:47.37687,8.54169".into(),
                at_limit.clone(),
                None
            )
            .is_ok()
        );
        let mut over = at_limit;
        over.push(PhotoAttachment {
            file_uri: f2.uri.clone(),
            alt: None,
        });
        assert!(
            build_photo_post(AUTHOR.into(), "geo:47.37687,8.54169".into(), over, None).is_err()
        );
    }

    fn items(n: usize) -> Vec<CollectionItem> {
        (1..=n)
            .map(|i| CollectionItem {
                uri: format!("https://www.openstreetmap.org/node/{i}"),
                note: None,
            })
            .collect()
    }

    #[test]
    fn collection_holds_up_to_100_places() {
        let built = build_collection(
            AUTHOR.into(),
            "Cafés".into(),
            Some("Good ones".into()),
            items(2),
        )
        .unwrap();
        let json: serde_json::Value = serde_json::from_str(&built.json).unwrap();
        assert_eq!(json["kind"], "collection");
        let content: serde_json::Value =
            serde_json::from_str(json["content"].as_str().unwrap()).unwrap();
        assert_eq!(content["name"], "Cafés");
        assert_eq!(
            content["items"][1]["uri"],
            "https://www.openstreetmap.org/node/2"
        );
        assert!(build_collection(AUTHOR.into(), "Full".into(), None, items(100)).is_ok());
        let err = build_collection(AUTHOR.into(), "Too big".into(), None, items(101)).unwrap_err();
        assert!(err.to_string().contains("100"), "{err}");
        assert!(build_collection(AUTHOR.into(), "  ".into(), None, items(1)).is_err());
    }

    #[test]
    fn collection_edits_make_new_versions() {
        let built = build_collection(AUTHOR.into(), "Cafés".into(), None, items(1)).unwrap();
        let head_edit = built.edit_id.clone().unwrap();
        let added = edit_collection(
            AUTHOR.into(),
            built.id.clone(),
            head_edit.clone(),
            built.json.clone(),
            CollectionEdit::Add {
                place: "https://osm.org/way/7".into(),
                note: Some("roof bar".into()),
            },
        )
        .unwrap()
        .unwrap();
        assert_eq!(added.id, built.id);
        let new_edit = added.edit_id.clone().unwrap();
        assert!(new_edit > head_edit, "{new_edit} > {head_edit}");
        assert_eq!(
            added.path,
            format!("/pub/social/v1/posts/{}/{new_edit}.json", built.id)
        );
        let post: PubkySocialPost = serde_json::from_str(&added.json).unwrap();
        let content: PubkySocialCollectionContent = serde_json::from_str(&post.content).unwrap();
        assert_eq!(content.items.len(), 2);
        assert_eq!(content.items[1].uri, "https://www.openstreetmap.org/way/7");
        assert_eq!(content.items[1].note.as_deref(), Some("roof bar"));

        // Adding a place already there, or removing one that is not, changes nothing.
        let again = edit_collection(
            AUTHOR.into(),
            built.id.clone(),
            new_edit.clone(),
            added.json.clone(),
            CollectionEdit::Add {
                place: "https://www.openstreetmap.org/way/7".into(),
                note: None,
            },
        )
        .unwrap();
        assert_eq!(again, None);
        let removed = edit_collection(
            AUTHOR.into(),
            built.id.clone(),
            new_edit.clone(),
            added.json.clone(),
            CollectionEdit::Remove {
                place: "https://www.openstreetmap.org/node/1".into(),
            },
        )
        .unwrap()
        .unwrap();
        let post: PubkySocialPost = serde_json::from_str(&removed.json).unwrap();
        let content: PubkySocialCollectionContent = serde_json::from_str(&post.content).unwrap();
        assert_eq!(content.items.len(), 1);
        let none = edit_collection(
            AUTHOR.into(),
            built.id,
            new_edit,
            added.json,
            CollectionEdit::Remove {
                place: "https://www.openstreetmap.org/node/99".into(),
            },
        )
        .unwrap();
        assert_eq!(none, None);
    }

    #[test]
    fn collection_edit_keeps_unknown_members_and_respects_the_cap() {
        let built = build_collection(AUTHOR.into(), "Full".into(), None, items(100)).unwrap();
        let head = built.edit_id.clone().unwrap();
        let err = edit_collection(
            AUTHOR.into(),
            built.id.clone(),
            head.clone(),
            built.json.clone(),
            CollectionEdit::Add {
                place: "geo:1,1".into(),
                note: None,
            },
        )
        .unwrap_err();
        assert!(err.to_string().contains("100"), "{err}");

        let mut post: serde_json::Value = serde_json::from_str(&built.json).unwrap();
        let mut content: serde_json::Value =
            serde_json::from_str(post["content"].as_str().unwrap()).unwrap();
        content["ext"] = serde_json::json!({"color": "red"});
        content["items"] = serde_json::json!([{"uri": "geo:1,1", "ext": {"star": true}}]);
        post["content"] = content.to_string().into();
        post["ext"] = serde_json::json!({"pinned": true});
        let edited = edit_collection(
            AUTHOR.into(),
            built.id,
            head,
            post.to_string(),
            CollectionEdit::Add {
                place: "geo:2,2".into(),
                note: None,
            },
        )
        .unwrap()
        .unwrap();
        let post: serde_json::Value = serde_json::from_str(&edited.json).unwrap();
        assert_eq!(post["ext"]["pinned"], true);
        let content: serde_json::Value =
            serde_json::from_str(post["content"].as_str().unwrap()).unwrap();
        assert_eq!(content["ext"]["color"], "red");
        assert_eq!(content["items"][0]["ext"]["star"], true);
        assert_eq!(content["items"][1]["uri"], "geo:2,2");
    }

    #[test]
    fn edit_refuses_non_lists() {
        let review = build_review(AUTHOR.into(), PLACE.into(), "hi".into()).unwrap();
        let err = edit_collection(
            AUTHOR.into(),
            review.id.clone(),
            review.id,
            review.json,
            CollectionEdit::Remove {
                place: PLACE.into(),
            },
        )
        .unwrap_err();
        assert!(err.to_string().contains("not a collection"), "{err}");
    }

    #[test]
    fn bookmark_filename_follows_the_spec() {
        let built = build_bookmark(AUTHOR.into(), PLACE.into()).unwrap();
        use base64::Engine;
        let expected = base64::engine::general_purpose::URL_SAFE_NO_PAD.encode(PLACE);
        assert_eq!(built.id, expected);
        assert_eq!(
            built.path,
            format!("/priv/social/v1/bookmarks/{expected}.json")
        );
        assert_eq!(
            built.uri,
            format!("pubky://{AUTHOR}/priv/social/v1/bookmarks/{expected}.json")
        );
        let json: serde_json::Value = serde_json::from_str(&built.json).unwrap();
        assert!(json.get("target").is_none());
        assert_eq!(bookmark_filename_of(&built.path), Some(expected.as_str()));
        assert!(!bookmark_needs_body(&expected));
        assert_eq!(bookmark_target_of(&expected, None).unwrap(), PLACE);
    }

    #[test]
    fn long_bookmark_targets_use_the_hash_form() {
        let long = format!("https://maps.example.com/place?q={}", "a".repeat(200));
        let built = build_bookmark(AUTHOR.into(), long.clone()).unwrap();
        assert!(built.id.starts_with('~'), "{}", built.id);
        assert_eq!(
            built.id,
            pubky_social_specs::bookmark_filename(&long).unwrap()
        );
        let json: serde_json::Value = serde_json::from_str(&built.json).unwrap();
        assert_eq!(json["target"], long);
        assert!(bookmark_needs_body(&built.id));
        assert_eq!(
            bookmark_target_of(&built.id, Some(built.json.as_bytes())).unwrap(),
            long
        );
        assert!(bookmark_target_of(&built.id, None).is_err());
    }

    #[test]
    fn bookmark_merge_skips_existing() {
        let fresh = bookmark_object(PLACE).unwrap();
        let stored = to_json(&PubkySocialBookmark {
            created_at: 5,
            target: None,
            extra: Default::default(),
        })
        .unwrap();
        let (kept, write) = merge_bookmark(AUTHOR, fresh.clone(), Some(stored.as_bytes())).unwrap();
        assert!(!write);
        assert_eq!(kept.json, stored);
        assert!(merge_bookmark(AUTHOR, fresh, None).unwrap().1);
    }

    #[test]
    fn versions_dir_checks_the_id() {
        let id = PubkySocialPost::default().create_id();
        assert_eq!(
            post_versions_dir(Root::Pub, &id).unwrap(),
            format!("/pub/social/v1/posts/{id}/")
        );
        assert_eq!(
            post_versions_dir(Root::Priv, &id).unwrap(),
            format!("/priv/social/v1/posts/{id}/")
        );
        assert!(post_versions_dir(Root::Pub, "../../x").is_err());
    }

    #[test]
    fn post_folders_name_their_post() {
        let id = PubkySocialPost::default().create_id();
        let folder = format!("/pub/social/v1/posts/{id}/");
        assert_eq!(post_folder_id(Root::Pub, &folder), Some(id.clone()));
        assert_eq!(post_folder_id(Root::Priv, &folder), None);
        assert_eq!(
            post_folder_id(Root::Priv, &format!("/priv/social/v1/posts/{id}/")),
            Some(id.clone())
        );
        assert_eq!(
            post_folder_id(Root::Pub, &format!("/pub/social/v1/posts/{id}/{id}.json")),
            None
        );
        assert_eq!(post_folder_id(Root::Pub, "/pub/social/v1/posts/x/"), None);
    }

    #[test]
    fn a_private_list_is_the_same_object_under_priv() {
        let public = build_collection(AUTHOR.into(), "Cafés".into(), None, items(2)).unwrap();
        let private =
            build_collection_in(Root::Priv, AUTHOR.into(), "Cafés".into(), None, items(2)).unwrap();
        assert!(
            private.path.starts_with("/priv/social/v1/posts/"),
            "{}",
            private.path
        );
        assert_eq!(
            private.uri,
            format!("pubky://{AUTHOR}/priv/social/v1/posts/{}", private.id)
        );
        assert_eq!(
            public.uri,
            format!("pubky://{AUTHOR}/pub/social/v1/posts/{}", public.id)
        );
        let content = collection_of(&private.json).expect("a list");
        assert_eq!(content.name, "Cafés");
        assert_eq!(content.items.len(), 2);
        assert_eq!(
            post_kind_of(&private.json),
            Some(PubkySocialPostKind::Collection)
        );

        let edited = edit_collection_in(
            Root::Priv,
            AUTHOR.into(),
            private.id.clone(),
            private.edit_id.clone().unwrap(),
            private.json.clone(),
            CollectionEdit::Remove {
                place: content.items[0].uri.clone(),
            },
        )
        .unwrap()
        .expect("changed");
        assert!(
            edited
                .path
                .starts_with(&format!("/priv/social/v1/posts/{}/", private.id))
        );
        assert_eq!(edited.uri, private.uri);
        assert_eq!(collection_of(&edited.json).unwrap().items.len(), 1);
    }

    #[test]
    fn build_list_mints_under_the_chosen_root() {
        let private = build_list(AUTHOR.into(), "Mine".into(), None, items(1), true).unwrap();
        assert!(
            private.path.starts_with("/priv/social/v1/posts/"),
            "{}",
            private.path
        );
        let public = build_list(AUTHOR.into(), "Ours".into(), None, items(1), false).unwrap();
        assert!(
            public.path.starts_with("/pub/social/v1/posts/"),
            "{}",
            public.path
        );
        assert!(build_list(AUTHOR.into(), "Big".into(), None, items(101), false).is_err());
    }

    #[test]
    fn revise_collection_updates_details_order_and_notes_while_preserving_other_items() {
        let p1 = "https://www.openstreetmap.org/node/1".to_string();
        let p2 = "https://www.openstreetmap.org/node/2".to_string();
        let p3 = "https://www.openstreetmap.org/node/3".to_string();
        let other = format!("pubky://{AUTHOR}/pub/pubky.app/posts/0034A0000001");
        let created = build_list(
            AUTHOR.into(),
            "Coffee".into(),
            Some("Old desc".into()),
            vec![
                CollectionItem {
                    uri: other.clone(),
                    note: None,
                },
                CollectionItem {
                    uri: p1.clone(),
                    note: Some("First note".into()),
                },
                CollectionItem {
                    uri: p2.clone(),
                    note: None,
                },
            ],
            false,
        )
        .unwrap();
        // Inject p3 to simulate another device adding a place before this offline edit reaches the server,
        // and inject an unknown field on the content envelope.
        let mut head: PubkySocialPost = serde_json::from_str(&created.json).unwrap();
        let mut content: PubkySocialCollectionContent =
            serde_json::from_str(&head.content).unwrap();
        content
            .items
            .push(PubkySocialCollectionItem::new(p3.clone(), None));
        content
            .extra
            .insert("future_field".into(), serde_json::json!(42));
        head.content = serde_json::to_string(&content).unwrap();
        let head_json = serde_json::to_string(&head).unwrap();

        // Revise title, clear description, reorder [p2, p1], set note on p2 and clear note on p1.
        let edited = edit_collection(
            AUTHOR.into(),
            created.id.clone(),
            created.edit_id.clone().unwrap(),
            head_json,
            CollectionEdit::Revise {
                name: Some("  Great Coffee  ".into()),
                set_description: true,
                description: Some("   ".into()),
                set_cover_image: false,
                cover_image: None,
                order: Some(vec![p2.clone(), p1.clone()]),
                notes: vec![
                    CollectionItem {
                        uri: p1.clone(),
                        note: Some("   ".into()),
                    },
                    CollectionItem {
                        uri: p2.clone(),
                        note: Some("  Quiet courtyard  ".into()),
                    },
                ],
            },
        )
        .unwrap()
        .expect("changed");

        let revised = collection_of(&edited.json).unwrap();
        assert_eq!(revised.name, "Great Coffee");
        assert_eq!(revised.description, None);
        assert_eq!(
            revised.extra.get("future_field"),
            Some(&serde_json::json!(42))
        );
        let uris: Vec<&str> = revised.items.iter().map(|i| i.uri.as_str()).collect();
        // Non-place `other` stays in slot 0; reordered [p2, p1] follow, and concurrent `p3` is preserved at the end.
        assert_eq!(
            uris,
            vec![other.as_str(), p2.as_str(), p1.as_str(), p3.as_str()]
        );
        assert_eq!(revised.items[1].note.as_deref(), Some("Quiet courtyard"));
        assert_eq!(revised.items[2].note, None);

        // No-op revise returns None.
        let noop = edit_collection(
            AUTHOR.into(),
            created.id.clone(),
            edited.edit_id.unwrap(),
            edited.json,
            CollectionEdit::Revise {
                name: Some("Great Coffee".into()),
                set_description: true,
                description: None,
                set_cover_image: false,
                cover_image: None,
                order: Some(vec![p2.clone(), p1.clone(), p3.clone()]),
                notes: vec![CollectionItem {
                    uri: p2,
                    note: Some("Quiet courtyard".into()),
                }],
            },
        )
        .unwrap();
        assert_eq!(noop, None);
    }

    #[test]
    fn revise_collection_sets_and_clears_cover_image_and_enforces_root_rules() {
        let jpeg = [0xFF, 0xD8, 0xFF, 0xE0, 0x00, 0x10];
        let pub_cover =
            build_collection_cover_file(AUTHOR.into(), jpeg.to_vec(), "image/jpeg".into(), false)
                .unwrap();
        let priv_cover =
            build_collection_cover_file(AUTHOR.into(), jpeg.to_vec(), "image/jpeg".into(), true)
                .unwrap();
        assert!(pub_cover.path.starts_with("/pub/social/v1/files/"));
        assert!(
            pub_cover
                .uri
                .starts_with(&format!("pubky://{AUTHOR}/pub/social/v1/files/"))
        );
        assert!(priv_cover.path.starts_with("/priv/pubky.maps/covers/"));
        assert!(
            priv_cover
                .uri
                .starts_with(&format!("pubky://{AUTHOR}/priv/pubky.maps/covers/"))
        );

        let pub_list =
            build_collection(AUTHOR.into(), "Public spots".into(), None, vec![]).unwrap();
        let with_cover = edit_collection(
            AUTHOR.into(),
            pub_list.id.clone(),
            pub_list.edit_id.clone().unwrap(),
            pub_list.json.clone(),
            CollectionEdit::Revise {
                name: None,
                set_description: false,
                description: None,
                set_cover_image: true,
                cover_image: Some(pub_cover.uri.clone()),
                order: None,
                notes: vec![],
            },
        )
        .unwrap()
        .expect("cover added");
        assert_eq!(
            collection_of(&with_cover.json)
                .unwrap()
                .cover_image
                .as_deref(),
            Some(pub_cover.uri.as_str())
        );

        // Public collection rejects a /priv cover file.
        assert!(
            edit_collection(
                AUTHOR.into(),
                pub_list.id.clone(),
                with_cover.edit_id.clone().unwrap(),
                with_cover.json.clone(),
                CollectionEdit::Revise {
                    name: None,
                    set_description: false,
                    description: None,
                    set_cover_image: true,
                    cover_image: Some(priv_cover.uri.clone()),
                    order: None,
                    notes: vec![],
                },
            )
            .is_err()
        );

        // Clearing cover removes it cleanly.
        let cleared = edit_collection(
            AUTHOR.into(),
            pub_list.id,
            with_cover.edit_id.unwrap(),
            with_cover.json,
            CollectionEdit::Revise {
                name: None,
                set_description: false,
                description: None,
                set_cover_image: true,
                cover_image: None,
                order: None,
                notes: vec![],
            },
        )
        .unwrap()
        .expect("cover cleared");
        assert_eq!(collection_of(&cleared.json).unwrap().cover_image, None);

        // Private collection accepts its own /priv cover file.
        let priv_list =
            build_list(AUTHOR.into(), "Private spots".into(), None, vec![], true).unwrap();
        let priv_edited = edit_collection_in(
            Root::Priv,
            AUTHOR.into(),
            priv_list.id,
            priv_list.edit_id.unwrap(),
            priv_list.json,
            CollectionEdit::Revise {
                name: None,
                set_description: false,
                description: None,
                set_cover_image: true,
                cover_image: Some(priv_cover.uri.clone()),
                order: None,
                notes: vec![],
            },
        )
        .unwrap()
        .expect("private cover added");
        assert_eq!(
            collection_of(&priv_edited.json)
                .unwrap()
                .cover_image
                .as_deref(),
            Some(priv_cover.uri.as_str())
        );
    }

    #[test]
    fn revise_collection_rejects_invalid_title_description_or_note() {
        let p1 = "https://www.openstreetmap.org/node/1".to_string();
        let created = build_list(
            AUTHOR.into(),
            "Coffee".into(),
            None,
            vec![CollectionItem {
                uri: p1.clone(),
                note: None,
            }],
            true,
        )
        .unwrap();
        let edit_id = created.edit_id.clone().unwrap();

        // Blank title rejected.
        assert!(
            edit_collection_in(
                Root::Priv,
                AUTHOR.into(),
                created.id.clone(),
                edit_id.clone(),
                created.json.clone(),
                CollectionEdit::Revise {
                    name: Some(" \u{0085} ".into()),
                    set_description: false,
                    description: None,
                    set_cover_image: false,
                    cover_image: None,
                    order: None,
                    notes: vec![],
                },
            )
            .is_err()
        );
        // Over-100 title rejected.
        assert!(
            edit_collection_in(
                Root::Priv,
                AUTHOR.into(),
                created.id.clone(),
                edit_id.clone(),
                created.json.clone(),
                CollectionEdit::Revise {
                    name: Some("a".repeat(101)),
                    set_description: false,
                    description: None,
                    set_cover_image: false,
                    cover_image: None,
                    order: None,
                    notes: vec![],
                },
            )
            .is_err()
        );
        // Over-500 description rejected.
        assert!(
            edit_collection_in(
                Root::Priv,
                AUTHOR.into(),
                created.id.clone(),
                edit_id.clone(),
                created.json.clone(),
                CollectionEdit::Revise {
                    name: None,
                    set_description: true,
                    description: Some("b".repeat(501)),
                    set_cover_image: false,
                    cover_image: None,
                    order: None,
                    notes: vec![],
                },
            )
            .is_err()
        );
        // Over-1000 note rejected.
        assert!(
            edit_collection_in(
                Root::Priv,
                AUTHOR.into(),
                created.id,
                edit_id,
                created.json,
                CollectionEdit::Revise {
                    name: None,
                    set_description: false,
                    description: None,
                    set_cover_image: false,
                    cover_image: None,
                    order: None,
                    notes: vec![CollectionItem {
                        uri: p1,
                        note: Some("c".repeat(1001)),
                    }],
                },
            )
            .is_err()
        );
    }

    #[test]
    fn add_many_and_remove_many_write_one_version_keep_concurrent_and_refuse_over_limit() {
        let existing = "https://www.openstreetmap.org/node/1".to_string();
        let other = format!("pubky://{AUTHOR}/pub/pubky.app/posts/0034A0000001");
        let created = build_list(
            AUTHOR.into(),
            "Spots".into(),
            None,
            vec![
                CollectionItem {
                    uri: other.clone(),
                    note: None,
                },
                CollectionItem {
                    uri: existing.clone(),
                    note: Some("keep note".into()),
                },
            ],
            true,
        )
        .unwrap();

        let batch: Vec<String> = (2..=31)
            .map(|n| format!("https://www.openstreetmap.org/node/{n}"))
            .collect();
        let mut with_dup = vec![
            "https://osm.org/node/1".to_string(),
            batch[0].clone(),
            batch[0].clone(),
        ];
        with_dup.extend(batch.iter().cloned());

        let added = edit_collection_in(
            Root::Priv,
            AUTHOR.into(),
            created.id.clone(),
            created.edit_id.clone().unwrap(),
            created.json.clone(),
            CollectionEdit::AddMany { places: with_dup },
        )
        .unwrap()
        .expect("changed");

        let parsed = collection_of(&added.json).unwrap();
        assert_eq!(parsed.items.len(), 32);
        assert_eq!(parsed.items[0].uri, other);
        assert_eq!(parsed.items[1].uri, existing);
        assert_eq!(parsed.items[1].note.as_deref(), Some("keep note"));
        assert_eq!(parsed.items[2].uri, batch[0]);
        assert_eq!(parsed.items[31].uri, batch[29]);

        // No-op AddMany returns None (no PUT).
        let noop = edit_collection_in(
            Root::Priv,
            AUTHOR.into(),
            created.id.clone(),
            added.edit_id.clone().unwrap(),
            added.json.clone(),
            CollectionEdit::AddMany {
                places: vec![existing.clone(), batch[0].clone()],
            },
        )
        .unwrap();
        assert_eq!(noop, None);

        // Over-limit batch is refused atomically without mutating.
        let too_many: Vec<String> = (1000..1070)
            .map(|n| format!("https://www.openstreetmap.org/node/{n}"))
            .collect();
        let err = edit_collection_in(
            Root::Priv,
            AUTHOR.into(),
            created.id.clone(),
            added.edit_id.clone().unwrap(),
            added.json.clone(),
            CollectionEdit::AddMany { places: too_many },
        );
        assert!(matches!(err, Err(CoreError::Validation { .. })));

        // RemoveMany removes all 30 added places in one version while keeping existing + other.
        let removed = edit_collection_in(
            Root::Priv,
            AUTHOR.into(),
            created.id,
            added.edit_id.unwrap(),
            added.json,
            CollectionEdit::RemoveMany { places: batch },
        )
        .unwrap()
        .expect("changed");
        let after = collection_of(&removed.json).unwrap();
        let uris: Vec<&str> = after.items.iter().map(|i| i.uri.as_str()).collect();
        assert_eq!(uris, vec![other.as_str(), existing.as_str()]);
    }

    #[test]
    fn only_lists_read_as_lists() {
        let review = build_review(
            AUTHOR.into(),
            "https://www.openstreetmap.org/node/1".into(),
            "Nice".into(),
        )
        .unwrap();
        assert!(collection_of(&review.json).is_none());
        assert_eq!(post_kind_of(&review.json), Some(PubkySocialPostKind::Note));
        assert!(collection_of("not json").is_none());
        assert_eq!(post_kind_of("[1]"), None);
    }

    #[test]
    fn place_posts_read_note_and_image_with_place_and_skip_non_places() {
        let review = build_review(
            AUTHOR.into(),
            "https://osm.org/node/42/".into(),
            "  Great espresso  ".into(),
        )
        .unwrap();
        let parsed_review = place_post_of(&review.id, &review.json).expect("review");
        assert_eq!(parsed_review.place, "https://www.openstreetmap.org/node/42");
        assert_eq!(parsed_review.kind, "note");
        assert_eq!(parsed_review.content, "Great espresso");
        assert!(parsed_review.at > 0);
        assert!(parsed_review.attachments.is_empty());

        let file = build_photo_file(
            AUTHOR.into(),
            b"\xFF\xD8\xFF\xE0".to_vec(),
            "image/jpeg".into(),
        )
        .unwrap();
        let photo_post = build_photo_post(
            AUTHOR.into(),
            "geo:47.376870,8.541690".into(),
            vec![PhotoAttachment {
                file_uri: file.uri.clone(),
                alt: Some("Front".into()),
            }],
            None,
        )
        .unwrap();
        let parsed_photo = place_post_of(&photo_post.id, &photo_post.json).expect("photo");
        assert_eq!(parsed_photo.place, "geo:47.37687,8.54169");
        assert_eq!(parsed_photo.kind, "image");
        assert_eq!(parsed_photo.content, "");
        assert_eq!(parsed_photo.attachments, vec![file.uri.clone()]);
        assert_eq!(
            parsed_photo.attachment_alts,
            vec![Some("Front".to_string())]
        );

        let status = PubkySocialPost::new(
            "Just saying hello".into(),
            PubkySocialPostKind::Note,
            Some(format!("pubky://{AUTHOR}/pub/pubky.app/posts/0034A0000001")),
            None,
            vec![],
        );
        assert!(place_post_of("0034A0000002", &serde_json::to_string(&status).unwrap()).is_none());
    }

    #[test]
    fn edit_place_post_mints_new_versions_keeps_extras_and_enforces_kind_rules() {
        let review = build_review(
            AUTHOR.into(),
            "https://osm.org/node/42".into(),
            "Nice terrace".into(),
        )
        .unwrap();
        let mut head_value: serde_json::Value = serde_json::from_str(&review.json).unwrap();
        head_value["ext"] = serde_json::json!({"client": "other"});
        let head_json = serde_json::to_string(&head_value).unwrap();
        let head_edit = review.edit_id.unwrap();

        // Unchanged text is a no-op (even with surrounding whitespace).
        assert_eq!(
            edit_place_post(
                AUTHOR.into(),
                review.id.clone(),
                head_edit.clone(),
                head_json.clone(),
                "  Nice terrace  ".into(),
                None,
            )
            .unwrap(),
            None
        );

        let edited = edit_place_post(
            AUTHOR.into(),
            review.id.clone(),
            head_edit.clone(),
            head_json.clone(),
            "Updated terrace note".into(),
            None,
        )
        .unwrap()
        .expect("new version");
        assert_eq!(edited.id, review.id);
        let new_edit = edited.edit_id.clone().unwrap();
        assert!(new_edit > head_edit);
        assert_eq!(
            edited.path,
            format!("/pub/social/v1/posts/{}/{new_edit}.json", review.id)
        );
        let edited_json: serde_json::Value = serde_json::from_str(&edited.json).unwrap();
        assert_eq!(edited_json["content"], "Updated terrace note");
        assert_eq!(
            edited_json["parent"],
            "https://www.openstreetmap.org/node/42"
        );
        assert_eq!(edited_json["ext"]["client"], "other");

        // Blank note and attaching photos to a note are refused.
        assert!(
            edit_place_post(
                AUTHOR.into(),
                review.id.clone(),
                new_edit.clone(),
                edited.json.clone(),
                "   ".into(),
                None,
            )
            .is_err()
        );
        assert!(
            edit_place_post(
                AUTHOR.into(),
                review.id.clone(),
                new_edit.clone(),
                edited.json,
                "Updated".into(),
                Some(vec![]),
            )
            .is_err()
        );

        // Image post: edit caption, alt and attachments while keeping existing attachment extras.
        let file1 = build_photo_file(
            AUTHOR.into(),
            b"\xFF\xD8\xFF\xE0first".to_vec(),
            "image/jpeg".into(),
        )
        .unwrap();
        let file2 = build_photo_file(
            AUTHOR.into(),
            b"\xFF\xD8\xFF\xE0second".to_vec(),
            "image/jpeg".into(),
        )
        .unwrap();
        let photo_post = build_photo_post(
            AUTHOR.into(),
            "geo:47.37687,8.54169".into(),
            vec![PhotoAttachment {
                file_uri: file1.uri.clone(),
                alt: Some("Front".into()),
            }],
            Some("Old caption".into()),
        )
        .unwrap();
        let mut photo_val: serde_json::Value = serde_json::from_str(&photo_post.json).unwrap();
        photo_val["attachments"][0]["extra_field"] = serde_json::json!("kept");
        let photo_head_json = serde_json::to_string(&photo_val).unwrap();
        let photo_head_edit = photo_post.edit_id.unwrap();

        assert!(
            edit_place_post(
                AUTHOR.into(),
                photo_post.id.clone(),
                photo_head_edit.clone(),
                photo_head_json.clone(),
                "Caption".into(),
                Some(vec![]),
            )
            .is_err(),
            "photo post requires at least one attachment"
        );

        let edited_photo = edit_place_post(
            AUTHOR.into(),
            photo_post.id.clone(),
            photo_head_edit,
            photo_head_json,
            "".into(),
            Some(vec![
                PhotoAttachment {
                    file_uri: file1.uri.clone(),
                    alt: Some("Updated alt".into()),
                },
                PhotoAttachment {
                    file_uri: file2.uri.clone(),
                    alt: None,
                },
            ]),
        )
        .unwrap()
        .expect("new photo version");
        let parsed = place_post_of(&photo_post.id, &edited_photo.json).unwrap();
        assert_eq!(parsed.content, "");
        assert_eq!(parsed.attachments, vec![file1.uri, file2.uri]);
        assert_eq!(
            parsed.attachment_alts,
            vec![Some("Updated alt".to_string()), None]
        );
        let raw_edited_photo: serde_json::Value = serde_json::from_str(&edited_photo.json).unwrap();
        assert_eq!(raw_edited_photo["attachments"][0]["extra_field"], "kept");

        // Refuses editing a collection post or another user's post URI.
        let list = build_collection(AUTHOR.into(), "Cafes".into(), None, vec![]).unwrap();
        assert!(
            edit_place_post(
                AUTHOR.into(),
                list.id.clone(),
                list.edit_id.unwrap(),
                list.json,
                "Other".into(),
                None,
            )
            .is_err()
        );
        assert!(
            own_social_post_id(
                AUTHOR,
                "pubky://otheruser000000000000000000000000000000000000000000/pub/social/v1/posts/0034A00000000"
            )
            .is_err()
        );
    }

    #[test]
    fn merge_post_attachments_preserves_concurrently_added_and_avoids_duplicates() {
        let f1 = PhotoAttachment {
            file_uri: format!("pubky://{AUTHOR}/pub/social/v1/files/F1.jpg"),
            alt: Some("One".into()),
        };
        let f2 = PhotoAttachment {
            file_uri: format!("pubky://{AUTHOR}/pub/social/v1/files/F2.jpg"),
            alt: Some("Two".into()),
        };
        let f3 = PhotoAttachment {
            file_uri: format!("pubky://{AUTHOR}/pub/social/v1/files/F3.jpg"),
            alt: Some("Three (other app)".into()),
        };
        let f4 = PhotoAttachment {
            file_uri: format!("pubky://{AUTHOR}/pub/social/v1/files/F4.jpg"),
            alt: Some("Four (added)".into()),
        };

        // keep=None without additions leaves head untouched.
        assert!(merge_post_attachments(vec![f1.clone()], None, vec![], None).is_none());

        // keep=None with an already-uploaded URI deduplicates on retry.
        let retry_none = merge_post_attachments(
            vec![f1.clone(), f2.clone()],
            None,
            vec![f2.clone(), f4.clone()],
            None,
        )
        .unwrap();
        assert_eq!(retry_none, vec![f1.clone(), f2.clone(), f4.clone()]);

        // User removed f1, kept f2 (with new alt), added f4 while another app added f3:
        // f1 stays removed, f2 and f4 stay, and f3 is preserved.
        let f2_edited = PhotoAttachment {
            file_uri: f2.file_uri.clone(),
            alt: Some("Two edited".into()),
        };
        let merged = merge_post_attachments(
            vec![f1.clone(), f2.clone(), f3.clone()],
            Some(vec![f2_edited.clone()]),
            vec![f4.clone()],
            Some(vec![f1.file_uri.clone(), f2.file_uri.clone()]),
        )
        .unwrap();
        assert_eq!(merged, vec![f2_edited.clone(), f3.clone(), f4.clone()]);

        // Retrying the same keep=Some edit after put already wrote f4 and dropped f1 does not duplicate f4.
        let retry_some = merge_post_attachments(
            vec![f2_edited.clone(), f3.clone(), f4.clone()],
            Some(vec![f2_edited.clone()]),
            vec![f4.clone()],
            Some(vec![f1.file_uri, f2.file_uri]),
        )
        .unwrap();
        assert_eq!(retry_some, vec![f2_edited, f3, f4]);
    }
}
