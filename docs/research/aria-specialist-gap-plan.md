# Source gap plan — 25 December 2026
Census is a set of MusicBrainz equivalence edges, not direct ingestion or access. 
No protected music, scores, media, lyrics, or app fanout. Source metadata is not a recording-level genre grant.

- Wave 1 already has independently corroborated Beatport, Cravo Albin and Jazz Discography hints; keep separate evidence scope.
- African Music Library: [artist P12925](https://www.wikidata.org/wiki/Property:P12925), [band P13832](https://www.wikidata.org/wiki/Property:P13832). CC0 Wikidata identifier crosswalk only; do not import AML catalog without verified rights. Namespaced identifiers prevent artist/band collisions.
- Triple J Unearthed: [P10249](https://www.wikidata.org/wiki/Property:P10249), CC0 identity crosswalk only.
- DOREMUS: [official CC BY 4.0 dataset](https://data.doremus.org/), [SPARQL endpoint](https://data.doremus.org/sparql). Exact sameAs only within existing work/recording/release scope, recheck MBID, preserve attribution. No title-only or composer-to-performer inference.
- AnimeThemes: [official API documentation](https://github.com/AnimeThemes/animethemes-api-docs). Metadata API exists; server code licence does not establish database reuse terms. Leave direct ingestion pending rights verification.
- Remaining no-census sources: Rap Music Guide, Circle Chart, Discografia Brasileira IMS, Afrodisc, African Music Archive Mainz, African Cassettes, Center for African Music, SAMAP, Québec Info Musique, 45worlds, Riddimguide, Roots Archives, Country Music Hall of Fame Digital Archive, Country Music Records: A Discography 1921–1942. Consult registry evidence links; until appropriate metadata rights or exact public CC0 links are established, retain as reference/coverage gaps. Do not silently label as integrated.
- Keep identity global; storefront availability (AMS country) is a separate assertion. Exact recording identity + positive recording-level genre with corroboration + official release + independent availability proof before any promotion.
