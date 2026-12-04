import { useEffect, useState } from 'react'
import { useForm } from 'react-hook-form'
import { zodResolver } from '@hookform/resolvers/zod'
import { z } from 'zod'
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query'
import { useParams } from 'react-router-dom'
import { documentErrorMessage, listDocuments, renameDocument } from '../api/documents'
import { DeleteDocumentDialog } from '../components/DeleteDocumentDialog'
import { ItemDialog, ItemDialogFooter, useItemDialogClose } from '../components/ItemDialog'
import { Button } from '../components/ui/Button'
import { Input } from '../components/ui/Input'
import { MAX_TITLE_LENGTH } from '../lib/documents'

const schema = z.object({
  title: z.string().trim().min(1, 'Required').max(MAX_TITLE_LENGTH, `At most ${MAX_TITLE_LENGTH} characters`),
})

type FormValues = z.infer<typeof schema>

export function EditDocument() {
  const { id } = useParams<{ id: string }>()
  const close = useItemDialogClose()
  const qc = useQueryClient()
  const [serverError, setServerError] = useState<string | null>(null)

  const { data: documents = [], isLoading } = useQuery({ queryKey: ['documents'], queryFn: listDocuments })
  const doc = documents.find((d) => d.id === Number(id))

  const {
    register,
    handleSubmit,
    reset,
    formState: { errors },
  } = useForm<FormValues>({ resolver: zodResolver(schema), defaultValues: { title: '' } })

  useEffect(() => {
    if (doc && !doc.unreadable) reset({ title: doc.title })
  }, [doc?.id, doc?.unreadable]) // eslint-disable-line react-hooks/exhaustive-deps

  const mutation = useMutation({
    mutationFn: (data: FormValues) => renameDocument(Number(id), data.title.trim()),
    onSuccess: () => {
      qc.invalidateQueries({ queryKey: ['documents'] })
      close()
    },
    onError: async (err) => setServerError(await documentErrorMessage(err)),
  })

  if (!doc) {
    return (
      <ItemDialog title="Edit item">
        <p className="text-sm text-soft">{isLoading ? 'Loading...' : 'Document not found.'}</p>
      </ItemDialog>
    )
  }

  return (
    <ItemDialog title="Edit item" actions={<DeleteDocumentDialog id={doc.id} name={doc.title} />}>
      <form
        onSubmit={handleSubmit((d) => {
          setServerError(null)
          mutation.mutate(d)
        })}
        className="space-y-3"
      >
        {doc.unreadable ? (
          <p role="alert" className="rounded-control border border-warn-border bg-warn-bg px-3 py-2 text-sm text-warn-text">
            This document cannot be decrypted, so it cannot be renamed or opened. You can still delete it.
          </p>
        ) : (
          <Input id="document-title" label="Title" error={errors.title?.message} {...register('title')} />
        )}
        {serverError && <p role="alert" className="text-xs text-weak-text">{serverError}</p>}
        <ItemDialogFooter>
          <Button type="button" variant="secondary" onClick={close}>
            Cancel
          </Button>
          {!doc.unreadable && (
            <Button type="submit" loading={mutation.isPending}>
              Save changes
            </Button>
          )}
        </ItemDialogFooter>
      </form>
    </ItemDialog>
  )
}
