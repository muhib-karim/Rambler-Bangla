"""Unit tests for the Phase 0 dictation scorer (scripts/score_dictation.py)."""
import importlib.util
import json
import re
import subprocess
import sys
import tempfile
import unittest
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
SCRIPT = ROOT / 'scripts/score_dictation.py'
CORPUS = ROOT / 'tests/dictation/bangla_eval.jsonl'

SPEC = importlib.util.spec_from_file_location('score_dictation', SCRIPT)
scorer = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(scorer)

# Small deliberate vocabularies: a lexical decision must never depend on the 89k shipped
# lexicon, otherwise a lexicon regeneration would silently change classification tests.
BN = {'আজ', 'কাজ', 'অনেক', 'বাড়ি', 'বারি', 'যাব', 'ভালো', 'অফিস', 'কাল', 'আমার',
      'এ', 'আছে', 'এক', 'দুই', 'তিন', 'খেয়েছ'}
EN = {'office', 'meeting', 'coffee'}


def score(say, heard, bangla=BN, english=EN, lang='bn'):
    return scorer.score_utterance({'id': 't', 'lang': lang, 'say': say}, heard, bangla, english)


class ScorerTests(unittest.TestCase):
    def test_exact_match_is_zero_error(self):
        result = score('আজ অনেক গরম লাগছে।', 'আজ অনেক গরম লাগছে।')
        self.assertEqual((result.subs, result.deletions, result.insertions), (0, 0, 0))
        self.assertEqual(result.valid_wrong + result.malformed + result.unverified, 0)
        self.assertEqual(result.wer, 0.0)

    def test_one_substitution_of_a_real_word(self):
        result = score('বাড়ি যাব', 'বারি যাব')
        self.assertEqual(result.subs, 1)
        self.assertEqual(result.valid_wrong, 1)
        self.assertEqual(result.malformed, 0)
        self.assertEqual(result.wer, 0.5)
        self.assertEqual(result.examples, ['বাড়ি -> বারি'])

    def test_one_deletion_is_a_missing_word(self):
        result = score('আজ কাজ অনেক', 'আজ কাজ')
        self.assertEqual(result.deletions, 1)
        self.assertEqual(result.subs + result.insertions, 0)
        self.assertEqual(result.wer, 1 / 3)
        self.assertEqual(result.examples, ['missing অনেক'])

    def test_insertion_is_counted_and_classified(self):
        result = score('আজ কাজ', 'আজ কাজ অনেক')
        self.assertEqual(result.insertions, 1)
        self.assertEqual(result.valid_wrong, 1)
        self.assertEqual(result.wer, 0.5)

    def test_out_of_vocabulary_word_is_malformed(self):
        result = score('ভালো', 'ভ্যালক')
        self.assertEqual(result.subs, 1)
        self.assertEqual(result.malformed, 1)
        self.assertEqual(result.valid_wrong, 0)
        self.assertEqual(result.unverified, 0)

    def test_unknown_token_is_unverified_when_no_vocabulary(self):
        result = score('আমার office', 'আমার offic', english=None)
        self.assertEqual(result.subs, 1)
        self.assertEqual(result.malformed, 0)
        self.assertEqual(result.unverified, 1)

    def test_mixed_script_utterance_is_tolerated(self):
        say = 'কাল আমার office এ meeting আছে।'
        result = score(say, say, lang='mixed')
        self.assertEqual(result.wer, 0.0)
        self.assertEqual(result.errors, 0)
        # English kept in Latin script is exact; Bengali transliteration of it is a real
        # error, and it is a substitution, not a malformed word.
        transliterated = score(say, 'কাল আমার অফিস এ meeting আছে।', lang='mixed')
        self.assertEqual(transliterated.subs, 1)
        self.assertEqual(transliterated.valid_wrong, 1)
        self.assertEqual(transliterated.malformed, 0)

    def test_normalization_ignores_punctuation_spacing_and_latin_case(self):
        self.assertEqual(score('আজ কাজ।', '  আজ   কাজ  ').wer, 0.0)
        self.assertEqual(score('আমার office', 'আমার Office', lang='mixed').wer, 0.0)
        self.assertEqual(score('আজ কাজ?', 'আজ কাজ!').wer, 0.0)

    def test_alignment_prefers_one_deletion_over_two_substitutions(self):
        result = score('এক দুই তিন', 'এক তিন')
        self.assertEqual(result.subs, 0)
        self.assertEqual(result.deletions, 1)
        self.assertEqual(result.errors, 1)

    def test_word_error_rate_uses_expected_token_count(self):
        result = score('আজ কাজ অনেক', 'আজ কাজ কত')
        self.assertEqual(result.n_expected, 3)
        self.assertEqual(result.errors, 1)
        self.assertAlmostEqual(result.wer, 1 / 3)


class CorpusTests(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.items = [json.loads(line) for line in
                     CORPUS.read_text(encoding='utf-8').splitlines() if line.strip()]

    def test_corpus_size_and_language_mix(self):
        self.assertEqual(len(self.items), 65)
        self.assertEqual(sum(item['lang'] == 'bn' for item in self.items), 50)
        self.assertEqual(sum(item['lang'] == 'mixed' for item in self.items), 15)

    def test_every_line_is_complete_and_unique(self):
        ids = [item['id'] for item in self.items]
        self.assertEqual(len(ids), len(set(ids)))
        for item in self.items:
            self.assertEqual(set(item) - {'id', 'lang', 'say', 'notes'}, set())
            self.assertIn(item['lang'], ('bn', 'mixed'))
            self.assertTrue(item['say'].strip(), item['id'])
            self.assertEqual(item['say'], item['say'].strip(), item['id'])

    def test_bengali_lines_stay_bengali_and_mixed_lines_mix(self):
        latin = re.compile(r'[A-Za-z]')
        for item in self.items:
            has_latin = bool(latin.search(item['say']))
            if item['lang'] == 'bn':
                self.assertFalse(has_latin, item['id'])
            else:
                self.assertTrue(has_latin, item['id'])


class CliTests(unittest.TestCase):
    def run_cli(self, *args, stdin=None):
        return subprocess.run([sys.executable, str(SCRIPT), *args], cwd=str(ROOT),
                              capture_output=True, text=True, input=stdin)

    def write_corpus(self, tmp, says):
        corpus = Path(tmp) / 'corpus.jsonl'
        corpus.write_text('\n'.join(
            json.dumps({'id': 'c%d' % i, 'lang': 'bn', 'say': say}, ensure_ascii=False)
            for i, say in enumerate(says)) + '\n', encoding='utf-8')
        return corpus

    def test_exact_transcript_scores_zero_and_prints_score_line(self):
        with tempfile.TemporaryDirectory() as tmp:
            corpus = self.write_corpus(tmp, ['আজ কাজ অনেক', 'বাড়ি যাব'])
            transcript = Path(tmp) / 'heard.txt'
            transcript.write_text('আজ কাজ অনেক\nবাড়ি যাব\n', encoding='utf-8')
            done = self.run_cli('--corpus', str(corpus), str(transcript))
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertEqual(done.stdout.strip().splitlines()[-1],
                         'SCORE overall_wer=0.0000 valid_wrong=0 malformed=0 missing=0')

    def test_piped_transcript_is_scored_and_errors_classified(self):
        with tempfile.TemporaryDirectory() as tmp:
            corpus = self.write_corpus(tmp, ['বাড়ি যাব', 'আজ কাজ'])
            done = self.run_cli('--corpus', str(corpus), stdin='বারি যাব\nআজ\n')
        self.assertEqual(done.returncode, 0, done.stderr)
        score_line = done.stdout.strip().splitlines()[-1]
        self.assertRegex(score_line,
                         r'^SCORE overall_wer=\d\.\d{4} valid_wrong=\d+ malformed=\d+ missing=\d+$')
        # 2 errors (1 substitution + 1 deletion) out of 4 expected tokens
        self.assertIn('overall_wer=0.5000', score_line)
        self.assertIn('valid_wrong=1', score_line)
        self.assertIn('missing=1', score_line)

    def test_line_count_mismatch_fails_closed(self):
        with tempfile.TemporaryDirectory() as tmp:
            corpus = self.write_corpus(tmp, ['আজ কাজ', 'বাড়ি যাব'])
            done = self.run_cli('--corpus', str(corpus), stdin='আজ কাজ\n')
        self.assertEqual(done.returncode, 2)
        self.assertIn('corpus has 2 utterances', done.stderr)

    def test_no_lexicon_still_reports_wer(self):
        with tempfile.TemporaryDirectory() as tmp:
            corpus = self.write_corpus(tmp, ['বাড়ি যাব'])
            done = self.run_cli('--no-lexicon', '--corpus', str(corpus), stdin='বারি যাব\n')
        self.assertEqual(done.returncode, 0, done.stderr)
        self.assertIn('overall_wer=0.5000', done.stdout)
        self.assertIn('valid_wrong=0', done.stdout)


class ShippedLexiconTests(unittest.TestCase):
    @unittest.skipUnless(scorer.BANGLA_LEXICON_JAVA.exists(), 'generated Bangla lexicon missing')
    def test_bangla_lexicon_decodes(self):
        lexicon = scorer.load_bangla_lexicon()
        self.assertGreater(len(lexicon), 50000)
        for word in ('বাড়ি', 'অফিস', 'খেয়েছ'):
            self.assertIn(word, lexicon)

    @unittest.skipUnless(scorer.ENGLISH_WORDS_JAVA.exists(), 'English word list missing')
    def test_english_lexicon_supports_code_mixing(self):
        english = scorer.load_english_lexicon()
        self.assertIn('office', english)
        self.assertIn('meeting', english)


if __name__ == '__main__':
    unittest.main()
