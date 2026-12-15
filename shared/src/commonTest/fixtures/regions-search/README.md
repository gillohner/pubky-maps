# Fixtures of the region search

- `seldwyla.search.db` is the search file of a made-up region: Seldwyla, a town that does not exist,
  with a village, Unterwil, 6 km east of it. Nothing in it is OpenStreetMap data. It is built by the
  region packs' pipeline ([gillohner/pubky-maps-regions](https://github.com/gillohner/pubky-maps-regions))
  from that repository's made-up extract, so the tests here read a file as the pipeline writes it:

  ```sh
  python3 scripts/build_search.py --extract tests/fixtures/search/seldwyla.osm.pbf --region seldwyla --out <this folder>
  ```

  Build it again when the pipeline's format or its extract changes, and commit the new file.
- `contract.json` is a copy of the pipeline's `tests/fixtures/search/contract.json`: text as search
  compares it, and the district and town of places among labels. The pipeline folds words and finds
  district and town as this app does (`normalizeForMatch`, `Localities`); both repositories' tests
  read these cases, so a change on one side fails until the other follows. Change it in both.
