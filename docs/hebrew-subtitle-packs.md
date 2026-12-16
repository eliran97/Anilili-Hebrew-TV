# Preparing a Hebrew subtitle season with Codex

Keep working files in a private folder. Use source subtitles for which you have permission to translate and import. You also need distribution rights for any pack shared with others or embedded in a public APK.

Create a JSON manifest and a series guide. Record names in English and Hebrew, established spellings for powers and places, speaker gender, relationships and forms of address. Add recurring jokes or language choices after reviewing an episode, then carry the guide forward. For unusual dialogue, include speaker and scene notes in the guide.

```json
{
  "authorized": true,
  "rights": "Describe your permission to use these subtitle sources",
  "seriesGuide": "series-guide.md",
  "episodes": [
    {
      "anilistId": 123,
      "season": 1,
      "episode": 1,
      "title": "Title of your authorized series",
      "videoVersion": "encode-a",
      "english": "english/s01e01.vtt"
    }
  ]
}
```

Run this command from the source repository. Use the same work directory on repeat runs.

```sh
python scripts/hebrew_pack.py prepare /path/to/season.json --work /path/to/private-work
```

Have Codex read each generated `batch-*.prompt.md` and create its neighboring `batch-*.he.json` file. Review the Hebrew for consistency, speaker gender and line breaks. Each batch includes nearby dialogue as context. The tool identifies work by episode and the SHA-256 of its original subtitle file, so completed batches remain available. If you revise the glossary, review completed batches that use affected terms.

```sh
python scripts/hebrew_pack.py pack /path/to/season.json --work /path/to/private-work --output /path/to/season.ahtvpack
```

The packer validates every cue ID and takes the timing from the source files. The output is UTF-8 JSON Lines. The first line declares `type`, `schema` and `rights`. Each remaining line contains an episode identity, video version, VTT header and an array of cues. Each cue has `startMs`, `endMs`, `en` and `he`. The TV imports complete packs in a single transaction.

To embed a distributable pack, add it to `app/src/tv/assets/subtitle-packs/` with a distinct versioned filename and rebuild. Reserve AniList ID zero for the supplied synthetic demo. The importer accepts real positive AniList IDs for user packs.
