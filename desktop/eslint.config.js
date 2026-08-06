import js from '@eslint/js'
import tseslint from 'typescript-eslint'
import importPlugin from 'eslint-plugin-import'

/**
 * The dependency rule, enforced rather than documented.
 *
 * Clean Architecture only holds if the arrows point inwards, and in practice they stop pointing
 * inwards the first time someone imports a Firebase type into a component "just for now". These
 * rules make that a build failure instead of a code review.
 */
export default tseslint.config(
  { ignores: ['out/**', 'dist/**', 'release/**', 'node_modules/**'] },
  js.configs.recommended,
  ...tseslint.configs.recommended,
  {
    plugins: { import: importPlugin },
    rules: {
      'import/no-restricted-paths': [
        'error',
        {
          zones: [
            {
              // The domain is the centre. It depends on nothing.
              target: './src/renderer/src/domain',
              from: './src/renderer/src',
              except: ['./domain'],
              message: 'domain/ must not import from other layers.'
            },
            {
              // Use cases and ports may know entities, nothing else.
              target: './src/renderer/src/application',
              from: './src/renderer/src',
              except: ['./domain', './application'],
              message: 'application/ may import only domain/.'
            },
            {
              // Firebase lives behind the ports. A component importing it directly defeats
              // every claim this architecture makes.
              target: './src/renderer/src/presentation',
              from: './src/renderer/src/infrastructure',
              message: 'presentation/ must go through application/ ports, never infrastructure/.'
            }
          ]
        }
      ]
    }
  }
)
