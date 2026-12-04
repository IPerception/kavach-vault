import { useRef, useState } from 'react'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { z } from 'zod'
import { useMutation, useQueryClient } from '@tanstack/react-query'
import { documentErrorMessage, uploadDocument } from '../api/documents'
import { ItemDialog, ItemDialogFooter, useItemDialogClose } from '../components/ItemDialog'
import { ItemTypeSwitch } from '../components/ItemTypeSwitch'
import { Button } from '../components/ui/Button'
import { Input } from '../components/ui/Input'
import { MAX_TITLE_LENGTH, checkDocumentFile, titleFromFilename } from '../lib/documents'

const schema = z.object({
  title: z.string().trim().min(1, 'Required').max(MAX_TITLE_LENGTH, `At most ${MAX_TITLE_LENGTH} characters`),
})

type FormValues = z.infer<typeof schema>

export function AddDocument() {
  const close = useItemDialogClose()
  const qc = useQueryClient()
  const [file, setFile] = useState<File | null>(null)
  const [fileError, setFileError] = useState<string | null>(null)
  const [progress, setProgress] = useState(0)
  const [serverError, setServerError] = useState<string | null>(null)
  const titleTouched = useRef(false)

  const {
    register,
    handleSubmit,
    setValue,
    formState: { errors },
  } = useForm<FormValues>({ resolver: zodResolver(schema), defaultValues: { title: '' } })
  const titleField = register('title')

  const mutation = useMutation({
    mutationFn: (data: FormValues & { file: File }) =>
      uploadDocument(data.file, data.title.trim(), setProgress),
    onMutate: () => {
      setProgress(0)
      setServerError(null)
    },
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ['documents'] })
      close()
    },
    onError: async (err) => setServerError(await documentErrorMessage(err)),
  })

  const onFileChange = (picked: File | undefined) => {
    setServerError(null)
    if (!picked) {
      setFile(null)
      setFileError(null)
      return
    }
    const problem = checkDocumentFile(picked)
    setFileError(problem)
    setFile(problem ? null : picked)
    if (!problem && !titleTouched.current) {
      setValue('title', titleFromFilename(picked.name), { shouldValidate: true })
    }
  }

  const onSubmit = (data: FormValues) => {
    if (!file) {
      setFileError('Choose a file')
      return
    }
    mutation.mutate({ ...data, file })
  }

  const uploading = mutation.isPending
  const percent = Math.round(progress * 100)

  return (
    <ItemDialog title="New item" actions={<ItemTypeSwitch current="document" />}>
      <form onSubmit={handleSubmit(onSubmit)} className="space-y-3">
        <Input
          id="document-file"
          label="File"
          type="file"
          accept=".pdf,.png,.jpg,.jpeg,.gif,.webp,application/pdf,image/png,image/jpeg,image/gif,image/webp"
          hint="PDF, PNG, JPEG, GIF or WebP, up to 50 MB. Encrypted before it is stored."
          error={fileError ?? undefined}
          className="h-auto py-1.5"
          onChange={(e) => onFileChange(e.target.files?.[0])}
        />
        <Input
          id="document-title"
          label="Title"
          placeholder="e.g. Passport scan"
          error={errors.title?.message}
          {...titleField}
          onChange={(e) => {
            titleTouched.current = true
            void titleField.onChange(e)
          }}
        />
        {uploading && (
          <div className="space-y-1">
            <div
              role="progressbar"
              aria-label="Upload progress"
              aria-valuemin={0}
              aria-valuemax={100}
              aria-valuenow={percent}
              className="h-1.5 overflow-hidden rounded-full bg-track"
            >
              <div className="h-full bg-accent transition-[width]" style={{ width: `${percent}%` }} />
            </div>
            <p className="text-xs text-muted">{percent < 100 ? `Uploading ${percent}%` : 'Encrypting...'}</p>
          </div>
        )}
        {serverError && <p role="alert" className="text-xs text-weak-text">{serverError}</p>}
        <ItemDialogFooter>
          <Button type="button" variant="secondary" onClick={close}>
            Cancel
          </Button>
          <Button type="submit" loading={uploading}>
            Upload
          </Button>
        </ItemDialogFooter>
      </form>
    </ItemDialog>
  )
}
